# My AI Live (Android)

Ứng dụng bong bóng nổi kiểu Messenger cho **Android 11+**: chạm 1 phát vào bong bóng để chụp màn hình hiện tại, gửi lên **Google Gemini API** và bật ngay câu trả lời siêu gọn 1–2 dòng bên cạnh bong bóng.

## Tính năng
- **Bong bóng nổi đè trên mọi app**: kéo thả tự do, tự hít cạnh trái/phải, kéo xuống dấu `✕` dưới đáy để ẩn.
- **Chạm 1 phát trả lời ngay**: tự ẩn bong bóng trong tích tắc để không che câu hỏi → chụp màn hình bằng `AccessibilityService` (không hiện pop-up xin quyền quay màn hình mỗi lần dùng) → hiển thị khung chữ trả lời xanh ngay cạnh bong bóng.
- **Thao tác nhanh trên câu trả lời**: chạm để ẩn ngay, nhấn giữ để sao chép, tự ẩn sau N giây (mặc định 8 giây).
- **Nhẹ & tối giản**: viết bằng Kotlin thuần + Gemini REST API (không kéo SDK nặng).

## Cách build file APK

### Cách 1: Build tự động trên GitHub (không cần cài Android Studio)
1. Push thư mục dự án lên một repo GitHub.
2. Vào tab **Actions** → chọn workflow **Build Android APK** → tải file `my-ai-live-debug-apk` (`app-debug.apk`) về điện thoại và cài đặt.

### Cách 2: Build trên máy tính bằng Android Studio
1. Mở thư mục dự án bằng **Android Studio** (JDK 17, Android SDK 35).
2. Chờ Gradle sync xong → chọn **Build → Build Bundle(s) / APK(s) → Build APK(s)** hoặc cắm điện thoại bấm **Run**.

## Cách thiết lập lần đầu trên điện thoại
1. Lấy API Key miễn phí tại [Google AI Studio](https://aistudio.google.com/apikey) và dán vào app.
2. Bấm **Mở cài đặt Trợ năng** → **Ứng dụng đã cài đặt** → bật **My AI Live**.
   - *Lưu ý Android 13–15*: Nếu cài từ file APK ngoài Google Play, Android có thể khóa mờ nút bật Trợ năng. Vào **Cài đặt → Ứng dụng → My AI Live → dấu `⋮` góc trên phải → Cho phép cài đặt bị hạn chế**, rồi quay lại bật Trợ năng.
3. Quay lại app và bấm **Lưu & Hiện bong bóng**.

## Giới hạn cần biết
- Yêu cầu **Android 11 (API 30) trở lên**.
- Các ứng dụng bật cờ bảo mật `FLAG_SECURE` (ngân hàng, phim bản quyền, một số app thi có chống chụp) sẽ bị hệ điều hành Android chặn chụp màn hình.
