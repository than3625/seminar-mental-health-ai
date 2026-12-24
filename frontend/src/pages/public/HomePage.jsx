import {
    FiBookOpen,
    FiTrendingUp,
    FiMessageCircle,
    FiFileText,
    FiShield,
    FiLock,
    FiFeather,
} from 'react-icons/fi';
import Button from '../../components/ui/Button.jsx';

const FEATURES = [
    {
        icon: FiBookOpen,
        title: 'Nhật ký gắn cảm xúc',
        description:
            'Ghi lại suy nghĩ mỗi ngày đi kèm nhãn tâm trạng tương ứng, dễ dàng xem lại, chỉnh sửa hoặc quản lý theo thời gian.',
    },
    {
        icon: FiTrendingUp,
        title: 'Theo dõi tâm trạng',
        description:
            'Lưu lại trạng thái cảm xúc qua từng khoảnh khắc và quan sát sự thay đổi, xu hướng tâm lý của bản thân một cách trực quan.',
    },
    {
        icon: FiMessageCircle,
        title: 'Trò chuyện AI hiểu ngữ cảnh',
        description:
            'Tâm sự bất cứ khi nào bạn cần. Trợ lý AI kết nối linh hoạt với lịch sử nhật ký và diễn biến tâm trạng gần đây khi phù hợp để phản hồi gần gũi hơn.',
    },
    {
        icon: FiFileText,
        title: 'Tri thức có trích dẫn',
        description:
            'Nội dung phản hồi tham khảo nguồn tài liệu sức khỏe tâm thần chính thống (WHO, NIMH, APA) kèm trích dẫn rõ ràng và minh bạch.',
    },
    {
        icon: FiShield,
        title: 'Nhận diện & hỗ trợ an toàn',
        description:
            'Chủ động phát hiện dấu hiệu căng thẳng nghiêm trọng hoặc tình huống khủng hoảng để ưu tiên cảnh báo và hướng dẫn kênh hỗ trợ kịp thời.',
    },
    {
        icon: FiLock,
        title: 'Riêng tư & bảo mật',
        description:
            'Nhật ký và lịch sử trò chuyện là không gian hoàn toàn riêng tư, được bảo vệ và tách biệt rõ ràng theo từng tài khoản người dùng.',
    },
];

const HomePage = () => {
    const handleScrollToFeatures = () => {
        document.getElementById('tinh-nang')?.scrollIntoView({ behavior: 'smooth' });
    };

    return (
        <div className="bg-background text-text-primary">
            <section className="px-6 md:px-16 py-24 md:py-32">
                <div className="max-w-3xl mx-auto text-center">
                    <div className="inline-flex items-center gap-2 px-4 py-1.5 rounded-full bg-surface-secondary border border-border text-text-secondary text-sm font-medium mb-8">
                        <FiFeather className="w-4 h-4 text-primary" />
                        <span>Người bạn đồng hành cho tâm trí</span>
                    </div>

                    <h1 className="font-heading text-4xl sm:text-5xl md:text-6xl font-bold text-text-primary leading-tight tracking-tight mb-6">
                        Một khoảng lặng nhẹ nhàng để hiểu chính mình.
                    </h1>

                    <p className="text-base md:text-lg text-text-secondary leading-relaxed max-w-2xl mx-auto mb-10">
                        MindContext giúp bạn viết nhật ký, theo dõi cảm xúc và trò chuyện cùng AI dựa trên ngữ cảnh cá nhân — trong một không gian riêng tư, ấm áp và không phán xét.
                    </p>

                    <div className="flex flex-col sm:flex-row items-center justify-center gap-4">
                        <Button to="/register" variant="primary" className="w-full sm:w-auto px-7 py-3">
                            Bắt đầu hành trình
                        </Button>
                        <button
                            type="button"
                            onClick={handleScrollToFeatures}
                            className="w-full sm:w-auto px-7 py-3 rounded-button border border-border bg-surface text-text-primary font-medium hover:bg-surface-secondary transition-colors cursor-pointer"
                        >
                            Khám phá MindContext
                        </button>
                    </div>
                </div>
            </section>

            <section
                id="tinh-nang"
                className="bg-surface border-y border-border px-6 md:px-16 py-20 md:py-24 scroll-mt-20"
            >
                <div className="max-w-6xl mx-auto">
                    <div className="max-w-2xl mx-auto text-center mb-14">
                        <h2 className="font-heading text-3xl md:text-4xl font-bold text-text-primary mb-4">
                            Mọi điều bạn cần để lắng nghe bản thân
                        </h2>
                        <p className="text-text-secondary text-base md:text-lg leading-relaxed">
                            Những công cụ đơn giản nhưng gắn kết, giúp bạn chăm sóc sức khỏe tinh thần nhẹ nhàng hơn mỗi ngày.
                        </p>
                    </div>

                    <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
                        {FEATURES.map((feature) => {
                            const Icon = feature.icon;
                            return (
                                <div
                                    key={feature.title}
                                    className="bg-background rounded-card border border-border p-8 shadow-soft transition-transform duration-200 hover:-translate-y-0.5"
                                >
                                    <div className="w-11 h-11 rounded-2xl bg-surface-secondary border border-border/60 flex items-center justify-center text-primary mb-6">
                                        <Icon className="w-5 h-5" />
                                    </div>
                                    <h3 className="font-heading text-xl font-bold text-text-primary mb-2.5">
                                        {feature.title}
                                    </h3>
                                    <p className="text-text-secondary text-sm md:text-[15px] leading-relaxed">
                                        {feature.description}
                                    </p>
                                </div>
                            );
                        })}
                    </div>
                </div>
            </section>

            <section className="px-6 md:px-16 py-20 md:py-24 bg-background">
                <div className="max-w-5xl mx-auto bg-primary rounded-3xl px-8 py-14 md:py-20 text-center text-text-inverse shadow-soft">
                    <h2 className="font-heading text-3xl md:text-4xl font-bold leading-snug max-w-xl mx-auto mb-4">
                        Bắt đầu mối quan hệ dịu dàng hơn với suy nghĩ của bạn.
                    </h2>
                    <p className="text-text-inverse/90 text-base md:text-lg max-w-lg mx-auto mb-8 leading-relaxed">
                        Không áp lực, không phán xét — chỉ là một khoảng không gian nhỏ lớn lên cùng bạn.
                    </p>
                    <Button
                        to="/register"
                        variant="secondary"
                        className="px-7 py-3 shadow-soft"
                    >
                        Tạo tài khoản miễn phí
                    </Button>
                </div>
            </section>
        </div>
    );
};

export default HomePage;