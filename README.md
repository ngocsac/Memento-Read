# MEMENTO READ

> *Đọc chậm lại - Sống sâu sắc hơn*

**MEMENTO READ** là ứng dụng Android cá nhân giúp số hóa sách giấy bằng camera điện thoại, xử lý từng trang sách thành tệp PDF rõ nét, gọn nhẹ và quản lý trọn vẹn trong tủ sách riêng tư ngay trên thiết bị.

Ứng dụng được xây dựng với triết lý tối giản, trang nhã và bảo toàn dữ liệu tuyệt đối: **hoạt động 100% ngoại tuyến (offline)**, không cần tài khoản, không kết nối Internet, không quảng cáo và không tích hợp OCR hay AI.

## Tính năng nổi bật

- **Số hóa sách giấy chính xác (CameraX & chọn ảnh)**
  - Quét từng trang hoặc chụp hàng loạt liên tiếp, tự nhận diện 4 mép/4 góc trang sách, căn chỉnh phối cảnh, làm phẳng và khử bóng đổ.
  - Hỗ trợ 6 chế độ lọc ảnh (Gốc, Tiêu chuẩn, Magic Color, Siêu nét, Thang xám, Đen trắng), tùy chọn chuẩn khổ A4 và tinh chỉnh độ sáng/tương phản.
  - Cho phép chọn tối đa **40 ảnh mỗi đợt** và nối tiếp nhiều đợt liên tục ngay tại màn hình xem lại lô quét (`Thêm ảnh`).

- **Documents to PDF & Tủ sách cá nhân**
  - Truy cập nhanh từ hai nút cố định ở đáy Tủ sách: **`+ Scan sách`** (mở màn *Documents to PDF*) và **`+ Thêm sách`**.
  - Hiển thị **ảnh bìa dọc** bên trái mỗi cuốn sách (tự dùng bìa minh họa mặc định khi chưa chọn), hỗ trợ thay đổi hoặc đặt lại bìa thủ công và tự động đóng gói kèm trong bản sao lưu.
  - Lưu trữ ghi chú ban đầu, trạng thái đọc (*Chưa đọc*, *Đang đọc*, *Đã hoàn thành*), tiến độ trang đang đọc và thống kê cá nhân.

- **Đọc & quản lý hàng trăm trang PDF mượt mà**
  - Nút **`Đọc sách PDF`** nổi bật ngay dưới phần *Giới thiệu & ghi chú ban đầu* ở màn Chi tiết sách.
  - Màn **`Danh sách trang sách`** riêng dạng lưới gọn 3–4 cột, phân **cụm 50 trang**, hỗ trợ nhảy nhanh đến số trang, chế độ chọn nhiều/chọn cụm/chọn hết siêu nhẹ, đổi thứ tự, thay thế trang và luôn hỏi xác nhận trước khi xóa.

- **Xuất PDF & Chia sẻ linh hoạt**
  - Ghép toàn bộ sách, theo khoảng trang hoặc theo các trang đã chọn thành một tệp PDF sắc nét, dung lượng tối ưu.
  - Lưu thẳng vào thiết bị hoặc chia sẻ qua các ứng dụng khác.

- **Sao lưu & Phục hồi an toàn (Google Drive / Thư mục máy)**
  - Tạo gói sao lưu **ZIP** chứa cơ sở dữ liệu Room SQLite, toàn bộ trang PDF, ảnh bìa sách và cấu hình máy quét — tùy chọn mã hóa **AES-256**.
  - Kiểm tra toàn vẹn bằng mã **SHA-256** và `PRAGMA integrity_check` trước khi hoán đổi dữ liệu; tự động hoàn nguyên dữ liệu cũ nếu có sự cố.
  - Chọn lưu/mở tệp qua trình chọn tệp hệ thống Android (**Google Drive** cài sẵn trên máy hoặc **thư mục tùy chọn trên điện thoại**), hỗ trợ ghim thư mục mặc định trên máy để sao lưu nhanh.

## Cam kết riêng tư & phạm vi thiết kế

- 100% xử lý và lưu trữ cục bộ trên thiết bị (Room SQLite + bộ nhớ riêng tư của ứng dụng).
- Không yêu cầu quyền `INTERNET`, không tài khoản người dùng, không đồng bộ máy chủ ngầm.
- Không OCR/nhận dạng văn bản, không chế độ đọc chữ, không nhập EPUB/TXT, không AI và không quảng cáo.

## Công nghệ sử dụng

- **Ngôn ngữ & UI**: Kotlin, Jetpack Compose, Material Design 3
- **Camera & Xử lý PDF**: Android CameraX, engine nhận diện/làm phẳng trang nội bộ, `FastPdfWriter`, `PdfPageRenderer`
- **Lưu trữ & Bảo mật**: Room SQLite, SharedPreferences, Android Storage Access Framework (SAF), AES-256-GCM + SHA-256
- **Kiểm thử**: JUnit & Robolectric

## Hướng dẫn sao lưu & chuyển đổi điện thoại

1. Mở tab **Thống kê** → nhấn **Sao lưu dữ liệu**.
2. Đặt tên tệp (tùy chọn bật mã hóa mật khẩu AES-256), sau đó chọn **Chọn nơi lưu (Drive / Máy)** hoặc lưu nhanh vào thư mục máy đã ghim.
3. Trên điện thoại mới, cài đặt MEMENTO READ → vào **Thống kê** → **Phục hồi từ tệp** → chọn tệp `.zip` đã sao lưu để khôi phục toàn bộ tủ sách, ảnh bìa và trang PDF.
