import { Link } from 'react-router-dom';

const Footer = () => {
    const handleScrollToFeatures = () => {
        document.getElementById('tinh-nang')?.scrollIntoView({ behavior: 'smooth' });
    };
    return (
        <footer className="bg-primary-dark text-text-inverse py-12 px-8 md:px-16">
            <div className="max-w-7xl mx-auto grid grid-cols-1 md:grid-cols-4 gap-8">

                <div className="col-span-1 md:col-span-2">
                    <h2 className="font-heading text-2xl font-bold mb-4">MindContext</h2>
                    <p className="text-primary-light max-w-sm leading-relaxed">
                        Người bạn đồng hành giúp bạn ghi lại suy nghĩ, thấu hiểu cảm xúc và xây dựng một không gian chăm sóc tinh thần lành mạnh mỗi ngày.
                    </p>
                </div>

                <div>
                    <h3 className="font-semibold text-lg mb-4 text-surface">Liên kết nhanh</h3>
                    <ul className="space-y-2">
                        <li>
                            <button
                                type="button"
                                onClick={handleScrollToFeatures}
                                className="text-primary-light hover:text-text-inverse transition cursor-pointer"
                            >
                                Tính năng
                            </button>
                        </li>
                        <li>
                            <Link to="/login" className="text-primary-light hover:text-text-inverse transition">
                                Đăng nhập
                            </Link>
                        </li>
                        <li>
                            <Link to="/register" className="text-primary-light hover:text-text-inverse transition">
                                Đăng ký tài khoản
                            </Link>
                        </li>
                    </ul>
                </div>

                <div>
                    <h3 className="font-semibold text-lg mb-4 text-surface">Liên hệ</h3>
                    <ul className="space-y-2">
                        <li><a href="mailto:hello@mindcontext.com" className="text-primary-light hover:text-surface transition">hello@mindcontext.com</a></li>
                        <li><span className="text-primary-light">Ho Chi Minh City, VN</span></li>
                    </ul>
                </div>

            </div>

            <div className="max-w-7xl mx-auto mt-12 pt-8 border-t border-primary text-center text-primary-light text-sm">
                <p>© {new Date().getFullYear()} MindContext. All rights reserved.</p>
                <p>
                    MindContext là công cụ đồng hành chăm sóc tinh thần, không thay thế tư vấn hay chẩn đoán y khoa chuyên nghiệp.
                </p>
            </div>
        </footer>
    );
};

export default Footer;
