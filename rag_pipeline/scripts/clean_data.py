from __future__ import annotations

import csv
import re
from dataclasses import dataclass
from pathlib import Path

import pandas as pd
import pymupdf
import pymupdf4llm
import trafilatura
from bs4 import BeautifulSoup

ROOT_DIR = Path(__file__).resolve().parents[1]
RAW_DIR = ROOT_DIR / "raw_documents"
PROCESSED_DIR = ROOT_DIR / "processed_documents"

METADATA_PATH = RAW_DIR / "metadata.csv"
CLEANING_REPORT_PATH = PROCESSED_DIR / "cleaning_report.csv"

REQUIRED_COLUMNS = [
    "source_id",
    "file_name",
    "title",
    "publisher",
    "url",
    "language",
    "doc_type",
    "topic",
    "recommendation_level",
    "accessed_at",
]
VALID_LEVELS = {"LEVEL_1", "LEVEL_2", "LEVEL_3"}
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")

# Chỉ các đuôi file này được xử lý ở script này.
# Các nguồn khác (ví dụ MHCC dạng .csv/.json) do script riêng xử lý.
SUPPORTED_SUFFIXES = {".pdf", ".html", ".htm"}

FOREIGN_CONTACT_REPLACEMENT = (
    "If you are in immediate distress or are thinking about hurting "
    "yourself, seek immediate support from a trusted person and "
    "appropriate local emergency or mental-health services."
)

# Câu chứa số khẩn cấp / đường dây nước ngoài sẽ bị thay bằng câu chung.
CONTACT_RE = re.compile(
    r"(988lifeline\.org|\b988\b|\b911\b|\b999\b|triple zero|"
    r"\b(?:call|dial|phone|ring|text|contact)\s+(?:nhs\s+)?(?:000|112|111)\b|"
    r"\bnhs\s*(?:111|24)\b|\b116\s?123\b|\b13\s?11\s?14\b|"
    r"\bsamaritans\b|\blifeline\b)",
    re.IGNORECASE,
)

# Chỉ đánh dấu để duyệt tay, không tự xóa.
MEDICATION_RE = re.compile(
    r"\b(sleeping pills?|sleeping tablets?|sleep medication|medications?|"
    r"medicines?|benzodiazepines?|antidepressants?|sedatives?|melatonin|"
    r"prescri\w+)\b",
    re.IGNORECASE,
)

NOISE_LINE_PATTERNS = [
    r"^page \d+(\s*(/|of)\s*\d+)?$",
    r"^\d+\s*/\s*\d+$",
    r"^-{3,}$",
    r"^\*\*==>.*omitted.*<==\*\*$",
    r"^nih publication no\.",
    r"^follow nimh on social media",
    r"^from the national institute of mental health$",
    r"^more resources$",
    r"^(download|share|print)$",
    r"^© world health organization",
    r"^creative commons",
    r"^isbn",
    r"^psychological first aid: guide for field workers",
]
NOISE_RES = [re.compile(p) for p in NOISE_LINE_PATTERNS]

LIST_PREFIX_RE = re.compile(r"^(\s*(?:[-*+]|\d+[.)])\s+)?(.*)$", re.DOTALL)
SENTENCE_SPLIT_RE = re.compile(r"(?<=[.!?])\s+")

REPORT_FIELDNAMES = [
    "source_id",
    "file_name",
    "status",
    "page_count",
    "char_count",
    "contains_foreign_contacts",
    "contains_medication",
    "metadata_warnings",
    "output_file",
]


@dataclass(frozen=True)
class DocumentMeta:
    source_id: str
    file_name: str
    title: str
    publisher: str
    url: str
    language: str
    doc_type: str
    topic: str
    recommendation_level: str
    accessed_at: str


@dataclass(frozen=True)
class CleanedDocument:
    source_id: str
    text: str
    page_count: int | None
    char_count: int
    contains_foreign_contacts: bool
    contains_medication: bool


def load_metadata() -> list[DocumentMeta]:
    if not METADATA_PATH.exists():
        raise FileNotFoundError(f"Metadata file not found: {METADATA_PATH}")

    frame = pd.read_csv(METADATA_PATH, keep_default_na=False, dtype=str)

    missing = set(REQUIRED_COLUMNS) - set(frame.columns)
    if missing:
        raise ValueError(f"Missing metadata columns: {sorted(missing)}")

    documents: list[DocumentMeta] = []
    seen_ids: set[str] = set()

    for row in frame.to_dict(orient="records"):
        values = {col: str(row[col]).strip() for col in REQUIRED_COLUMNS}

        if not values["source_id"]:
            raise ValueError("Found a metadata row with empty source_id.")
        if values["source_id"] in seen_ids:
            raise ValueError(f"Duplicate source_id: {values['source_id']}")
        seen_ids.add(values["source_id"])

        documents.append(DocumentMeta(**values))

    return documents


def validate_metadata_row(document: DocumentMeta) -> list[str]:
    warnings: list[str] = []
    if document.recommendation_level not in VALID_LEVELS:
        warnings.append(f"invalid level: {document.recommendation_level}")
    if not DATE_RE.match(document.accessed_at):
        warnings.append(f"accessed_at not YYYY-MM-DD: {document.accessed_at}")
    if not document.file_name:
        warnings.append("empty file_name")
    return warnings


def is_supported_source(document: DocumentMeta) -> bool:
    """True nếu file thuộc loại script này xử lý (PDF/HTML)."""
    return Path(document.file_name).suffix.lower() in SUPPORTED_SUFFIXES


def is_noise_line(line: str) -> bool:
    lowered = line.strip().lower()
    return any(pattern.search(lowered) for pattern in NOISE_RES)


def clean_markdown_text(text: str) -> str:
    """Làm sạch Markdown, giữ tiêu đề, danh sách, bảng và thụt lề."""
    text = text.replace("\u00ad", "").replace("\ufeff", "").replace("\u200b", "")
    text = text.replace("\u00a0", " ")

    # Nối từ bị ngắt dòng bằng dấu gạch (chỉ chữ thường để tránh phá từ ghép).
    text = re.sub(r"([a-z])-\n([a-z])", r"\1\2", text)

    cleaned_lines: list[str] = []
    for line in text.splitlines():
        right_trimmed = line.rstrip()
        if not right_trimmed.strip():
            cleaned_lines.append("")
            continue
        if is_noise_line(right_trimmed):
            continue
        cleaned_lines.append(right_trimmed)

    text = "\n".join(cleaned_lines)
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def contains_foreign_contacts(text: str) -> bool:
    return bool(CONTACT_RE.search(text))


def contains_medication(text: str) -> bool:
    return bool(MEDICATION_RE.search(text))


def remove_foreign_contacts(text: str) -> str:
    """Thay câu chứa liên hệ khẩn cấp nước ngoài bằng một câu chung (1 lần/tài liệu)."""
    output_lines: list[str] = []
    inserted = False

    for line in text.split("\n"):
        if not CONTACT_RE.search(line):
            output_lines.append(line)
            continue

        match = LIST_PREFIX_RE.match(line)
        prefix = match.group(1) or ""
        body = match.group(2)

        kept: list[str] = []
        for sentence in SENTENCE_SPLIT_RE.split(body):
            if CONTACT_RE.search(sentence):
                if not inserted:
                    kept.append(FOREIGN_CONTACT_REPLACEMENT)
                    inserted = True
            else:
                kept.append(sentence)

        if kept:
            output_lines.append(prefix + " ".join(kept))

    text = "\n".join(output_lines)
    return re.sub(r"\n{3,}", "\n\n", text).strip()


def extract_pdf_with_pymupdf4llm(pdf_path: Path) -> tuple[str, int]:
    md_content = pymupdf4llm.to_markdown(str(pdf_path), write_images=False)

    with pymupdf.open(pdf_path) as doc:
        page_count = len(doc)

    return clean_markdown_text(md_content), page_count


def extract_main_text_from_html(html: str, url: str | None) -> str:
    extracted = trafilatura.extract(
        html,
        url=url,
        output_format="markdown",
        include_comments=False,
        include_tables=True,
        include_formatting=True,
        favor_recall=True,
    )

    if extracted and len(extracted) > 500:
        return clean_markdown_text(extracted)

    soup = BeautifulSoup(html, "html.parser")

    unwanted_selectors = [
        "script",
        "style",
        "noscript",
        "nav",
        "header",
        "footer",
        "aside",
        "iframe",
        "form",
        "[role='navigation']",
        ".social-share",
        ".related-links",
        ".newsletter-signup",
        ".cookie-banner",
    ]
    for selector in unwanted_selectors:
        for node in soup.select(selector):
            node.decompose()

    main_node = (
            soup.select_one("main")
            or soup.select_one("article")
            or soup.select_one("[role='main']")
            or soup.body
    )

    text = (
        main_node.get_text(separator="\n", strip=True)
        if main_node
        else ""
    )
    return clean_markdown_text(text)


def clean_document(document: DocumentMeta) -> CleanedDocument:
    source_path = RAW_DIR / document.file_name

    if not document.file_name or not source_path.exists():
        raise FileNotFoundError(f"Source file not found: {source_path}")

    suffix = source_path.suffix.lower()

    if suffix == ".pdf":
        text, page_count = extract_pdf_with_pymupdf4llm(source_path)
    elif suffix in {".html", ".htm"}:
        html = source_path.read_text(encoding="utf-8", errors="replace")
        text = extract_main_text_from_html(html, url=document.url or None)
        page_count = None
    else:
        raise ValueError(f"Unsupported source file type: {source_path.suffix}")

    if not text.strip():
        raise ValueError("Extracted text is empty.")

    # Tính cờ TRƯỚC khi thay thế để báo cáo phản ánh nội dung gốc.
    flagged_contacts = contains_foreign_contacts(text)
    flagged_medication = contains_medication(text)

    text = remove_foreign_contacts(text)

    return CleanedDocument(
        source_id=document.source_id,
        text=text,
        page_count=page_count,
        char_count=len(text),
        contains_foreign_contacts=flagged_contacts,
        contains_medication=flagged_medication,
    )


def write_cleaned_document(
        document: DocumentMeta,
        cleaned: CleanedDocument,
) -> Path:
    source_path = RAW_DIR / document.file_name
    output_path = PROCESSED_DIR / source_path.with_suffix(".md").name

    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(cleaned.text, encoding="utf-8")
    return output_path


def write_cleaning_report(records: list[dict[str, object]]) -> None:
    with CLEANING_REPORT_PATH.open("w", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=REPORT_FIELDNAMES)
        writer.writeheader()
        writer.writerows(records)


def build_report_record(
        document: DocumentMeta,
        status: str,
        warnings: list[str],
        cleaned: CleanedDocument | None = None,
        output_path: Path | None = None,
) -> dict[str, object]:
    return {
        "source_id": document.source_id,
        "file_name": document.file_name,
        "status": status,
        "page_count": cleaned.page_count if cleaned else None,
        "char_count": cleaned.char_count if cleaned else 0,
        "contains_foreign_contacts": (
            cleaned.contains_foreign_contacts if cleaned else False
        ),
        "contains_medication": cleaned.contains_medication if cleaned else False,
        "metadata_warnings": "; ".join(warnings),
        "output_file": str(output_path) if output_path else "",
    }


def main() -> None:
    documents = load_metadata()
    if not documents:
        raise RuntimeError("No documents found in metadata.csv.")

    PROCESSED_DIR.mkdir(parents=True, exist_ok=True)

    report_records: list[dict[str, object]] = []
    failed = 0
    skipped = 0

    for document in documents:
        warnings = validate_metadata_row(document)

        # Nguồn không phải PDF/HTML (ví dụ MHCC) do script khác xử lý.
        if not is_supported_source(document):
            skipped += 1
            report_records.append(
                build_report_record(
                    document,
                    "skipped: not a PDF/HTML source (handled by another script)",
                    warnings,
                )
            )
            print(f"[SKIP] {document.source_id}: {document.file_name}")
            continue

        try:
            cleaned = clean_document(document)
            output_path = write_cleaned_document(document, cleaned)

            report_records.append(
                build_report_record(
                    document, "success", warnings, cleaned, output_path
                )
            )

            flags = []
            if cleaned.contains_foreign_contacts:
                flags.append("CONTACTS")
            if cleaned.contains_medication:
                flags.append("MEDICATION")
            if warnings:
                flags.append("META_WARN")
            flag_text = f" [{', '.join(flags)}]" if flags else ""
            print(f"[OK] {document.source_id}: {cleaned.char_count} chars{flag_text}")

        except Exception as error:
            failed += 1
            report_records.append(
                build_report_record(document, f"failed: {error}", warnings)
            )
            print(f"[FAILED] {document.source_id}: {error}")

    write_cleaning_report(report_records)

    ok = len(documents) - failed - skipped
    print(
        f"\nDone: {ok} ok, {failed} failed, {skipped} skipped. "
        f"Report: {CLEANING_REPORT_PATH}"
    )


if __name__ == "__main__":
    main()