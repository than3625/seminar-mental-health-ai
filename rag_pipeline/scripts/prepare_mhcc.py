from __future__ import annotations

import csv
import json
import re
from pathlib import Path

import pandas as pd

ROOT_DIR = Path(__file__).resolve().parents[1]
RAW_DIR = ROOT_DIR / "raw_documents"
PROCESSED_DIR = ROOT_DIR / "processed_documents"

METADATA_PATH = RAW_DIR / "metadata.csv"
SOURCE_ID = "mhcc"
OUTPUT_PATH = PROCESSED_DIR / "mhcc_pairs.jsonl"
REPORT_PATH = PROCESSED_DIR / "mhcc_report.csv"

DROP_DUPLICATES = True

CONTEXT_NAMES = ("context", "question", "input", "prompt")
RESPONSE_NAMES = ("response", "answer", "output", "reply")

FLAG_PATTERNS = {
    "contact": re.compile(
        r"(https?://|www\.|\b[\w.+-]+@[\w-]+\.[\w.]+\b|"
        r"\b\d{3}[-.\s]\d{3}[-.\s]\d{4}\b|\b988\b|\b911\b|\b999\b|lifeline)",
        re.IGNORECASE,
    ),
    "medication": re.compile(
        r"\b(medications?|medicines?|antidepressants?|benzodiazepines?|"
        r"sedatives?|prescri\w+|dosage|mg)\b",
        re.IGNORECASE,
    ),
}


def find_source_file() -> Path:
    frame = pd.read_csv(METADATA_PATH, keep_default_na=False, dtype=str)
    rows = frame[frame["source_id"].str.strip() == SOURCE_ID]
    if rows.empty:
        raise ValueError(f"No metadata row with source_id='{SOURCE_ID}'.")
    file_name = rows.iloc[0]["file_name"].strip()
    path = RAW_DIR / file_name
    if not path.exists():
        raise FileNotFoundError(f"MHCC file not found: {path}")
    return path


def load_frame(path: Path) -> pd.DataFrame:
    suffix = path.suffix.lower()
    if suffix == ".csv":
        frame = pd.read_csv(path, dtype=str, keep_default_na=False, encoding="utf-8-sig")
    elif suffix in {".json", ".jsonl"}:
        try:
            frame = pd.read_json(path, lines=True, dtype=False)
        except ValueError:
            frame = pd.read_json(path, dtype=False)
    else:
        raise ValueError(f"Unsupported file type: {suffix}")
    return frame.fillna("").astype(str)


def pick_column(columns: list[str], names: tuple[str, ...]) -> str:
    lowered = {col.lower(): col for col in columns}
    for name in names:
        if name in lowered:
            return lowered[name]
    raise ValueError(f"None of {names} found. Columns available: {columns}")


def flags_for(text: str) -> list[str]:
    return [name for name, pattern in FLAG_PATTERNS.items() if pattern.search(text)]


def main() -> None:
    source_path = find_source_file()
    frame = load_frame(source_path)

    context_col = pick_column(list(frame.columns), CONTEXT_NAMES)
    response_col = pick_column(list(frame.columns), RESPONSE_NAMES)

    total = len(frame)
    empty_dropped = 0
    duplicate_dropped = 0
    seen: set[tuple[str, str]] = set()
    records: list[dict[str, object]] = []

    for row in frame.to_dict(orient="records"):
        context = row[context_col]
        response = row[response_col]

        # Chỉ dùng bản strip để kiểm tra; văn bản gốc được giữ nguyên.
        if not context.strip() or not response.strip():
            empty_dropped += 1
            continue

        key = (context.strip(), response.strip())
        if DROP_DUPLICATES and key in seen:
            duplicate_dropped += 1
            continue
        seen.add(key)

        combined = f"{context}\n{response}"
        records.append(
            {
                "pair_id": f"{SOURCE_ID}_{len(records) + 1:04d}",
                "context": context,
                "response": response,
                "flags": flags_for(combined),
            }
        )

    PROCESSED_DIR.mkdir(parents=True, exist_ok=True)
    with OUTPUT_PATH.open("w", encoding="utf-8") as file:
        for record in records:
            file.write(json.dumps(record, ensure_ascii=False) + "\n")

    flagged_contact = sum("contact" in r["flags"] for r in records)
    flagged_medication = sum("medication" in r["flags"] for r in records)

    with REPORT_PATH.open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file)
        writer.writerow(["metric", "value"])
        writer.writerows(
            [
                ["source_file", source_path.name],
                ["context_column", context_col],
                ["response_column", response_col],
                ["rows_in", total],
                ["dropped_empty", empty_dropped],
                ["dropped_duplicate", duplicate_dropped],
                ["pairs_out", len(records)],
                ["flagged_contact", flagged_contact],
                ["flagged_medication", flagged_medication],
            ]
        )

    print(
        f"[OK] {len(records)}/{total} pairs -> {OUTPUT_PATH.name} "
        f"(contact flags: {flagged_contact}, medication flags: {flagged_medication})"
    )


if __name__ == "__main__":
    main()