# VeboTV Box (Android 7.0+ TV Box)

## Tính năng chính
- Chạy mượt trên **Android 7.0 (API 24) trở lên**, hỗ trợ cả Android TV chính chủ (Leanback Launcher) và Android Box thường (AOSP).
- 3 mục rõ ràng điều khiển bằng Remote TV: **Đang diễn ra**, **Sắp diễn ra**, **Lịch trình**.
- Ô chọn trận đấu trực quan giống giao diện Web: **Tên giải đấu**, **Nhãn LIVE / Giờ đá**, **Logo 2 đội**, **Tên 2 đội**, **Tỷ số / VS**.
- Trình phát **chỉ hiện Video toàn màn hình** (Media3 ExoPlayer bắt luồng `.m3u8`/`.flv` + chế độ dự phòng Phóng Khung Video & Xóa Sạch Chat Chữ).
- Nút **⚙️ Nguồn Web** ngay trên màn hình giúp đổi tên miền bằng điều khiển nếu `vebotv.to` thay đổi địa chỉ.

## Cách lấy file cài đặt `.apk` tự động qua GitHub (Không cần cài Android Studio)
1. Tạo 1 tài khoản tại https://github.com và bấm **New repository** (đặt tên ví dụ `vebotv-box`).
2. Giải nén file `VeboTV-AndroidBox.zip` này ra một thư mục.
3. Trên GitHub, bấm **uploading an existing file**, kéo toàn bộ các file/thư mục bên trong (gồm `.github`, `app`, `gradle`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`) thả vào rồi bấm **Commit changes**.
4. Chuyển sang tab **Actions** trên GitHub, chờ khoảng 2–3 phút cho tiến trình **Build VeboTV Android Box APK** hiện tích xanh ✅.
5. Bấm vào tiến trình đó, kéo xuống mục **Artifacts** -> tải **`VeboTV-AndroidBox-APK`** về máy, giải nén ra sẽ có file **`app-debug.apk`** để chép vào USB hoặc gửi qua ứng dụng *Send Files to TV* cài lên Android Box!
