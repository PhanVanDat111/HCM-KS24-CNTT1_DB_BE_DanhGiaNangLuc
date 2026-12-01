# Bài làm CinemaBox – Database + Backend

Họ tên: Phan Văn Đạt 
Mã sinh viên: N24DTCN013
Lớp: k24-CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [ ] I1  - [ ] I2  - [ ] I3  - [ ] Endpoint GET /api/movies/{id}/showtimes
- [ ] F1  - [ ] F2  - [ ] F3  - [ ] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

Sử dụng **khoá bi quan (Pessimistic Locking)** với `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`) trên bản ghi `Showtime` tại `ShowtimeRepository.findByIdForUpdate`, kết hợp với ràng buộc mức cơ sở dữ liệu `CONSTRAINT chk_showtimes_available_seats CHECK (available_seats >= 0)` trong `schema.sql`.
Cách này tuần tự hoá các giao dịch đặt vé đồng thời vào cùng một suất chiếu ngay ở tầng DB (trong khi các suất chiếu khác không bị chặn lẫn nhau), đảm bảo luôn đọc được `available_seats` mới nhất và không từ chối oan request hợp lệ khi còn đủ ghế như optimistic locking khi gặp độ trễ 80ms của cổng thanh toán. Đã kiểm chứng bằng test đa luồng `BookingApiTest.datVeDongThoiNhieuLuongLanThanhToanLoi` (20 luồng chạy đồng thời).

### Cách bạn hoàn tác khi thanh toán lỗi

Phương thức `BookingService.create` được bọc trong `@Transactional`. Khi `PaymentGateway.charge` ném `PaymentFailedException` (một `RuntimeException`), Spring tự động đánh dấu rollback toàn bộ transaction: số ghế `available_seats` vừa trừ được hoàn tác về giá trị ban đầu, không có bản ghi `Booking` nào được commit và khoá dòng được giải phóng cho các luồng đang chờ; `GlobalExceptionHandler` bắt `PaymentFailedException` và trả về HTTP `402 PAYMENT_FAILED`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp `vn.rikkei.cinemabox.BookingApiTest`:
- `datVeThanhCongVaTinhGiamGiaGold`: Kiểm tra đặt vé thành công trả 201, tính đúng tiền thường và giảm 5% cho khách `GOLD`, trừ đúng `available_seats`.
- `loiValidationVaKhongTimThayVaKhongDuGhe`: Kiểm tra trả 400 `VALIDATION_FAILED` khi `quantity` ngoài `[1, 5]`, 404 `NOT_FOUND` khi khách/suất không tồn tại, 409 `NOT_ENOUGH_SEATS` khi hết ghế.
- `thanhToanBiTuChoiThiDuLieuDuocHoanTac`: Kiểm tra giao dịch > 1.000.000đ bị từ chối trả 402 `PAYMENT_FAILED`, `available_seats` giữ nguyên và không có vé `CONFIRMED` mới.
- `huyVeThanhCongVaChặnHuyLai`: Kiểm tra `POST /api/bookings/{id}/cancel` chuyển trạng thái sang `CANCELLED`, trả lại ghế, và trả 409 `INVALID_STATE` nếu huỷ lại hoặc 404 nếu vé không tồn tại.
- `datVeDongThoiNhieuLuongLanThanhToanLoi`: Gửi đồng thời 20 luồng vào 2 suất chiếu (có cả luồng thanh toán lỗi 402 và luồng hợp lệ 201), kiểm chứng không bán vượt số ghế, số dư ghế chính xác và mọi vé `CONFIRMED` đều có `payment_ref`.
- `rangBuocDbChanAvailableSeatsAm`: Kiểm tra ràng buộc `CHECK (available_seats >= 0)` ở DB chặn cập nhật âm.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Triển khai API đặt vé an toàn khi nhiều người đặt cùng lúc | Dùng `@Lock(LockModeType.PESSIMISTIC_WRITE)` trên `Showtime` trong `@Transactional` | Giữ nguyên vì phù hợp với độ trễ 80ms của `FakePaymentGateway`, tránh lỗi retry của optimistic lock; đã kiểm chứng bằng test 20 luồng đồng thời `datVeDongThoiNhieuLuongLanThanhToanLoi`. |
| 2 | Cách hoàn tác khi cổng thanh toán từ chối | Để `PaymentFailedException` (unchecked) ném ra khỏi `@Transactional` để Spring rollback tự động | Giữ và bổ sung handler trả `402 PAYMENT_FAILED` trong `GlobalExceptionHandler`; kiểm chứng bằng `thanhToanBiTuChoiThiDuLieuDuocHoanTac`. |
| 3 | Chống huỷ vé trùng lặp khi gọi `/cancel` đồng thời | Dùng `PESSIMISTIC_WRITE` trên `Booking` trước khi khoá `Showtime` | Giữ để tránh cộng dồn ghế 2 lần khi huỷ đồng thời, đồng thời không deadlock với luồng tạo vé mới. |
