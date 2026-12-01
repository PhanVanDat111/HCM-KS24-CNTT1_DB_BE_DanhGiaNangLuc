package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BookingApiTest {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    private ResponseEntity<Map> postJson(String url, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity(url, new HttpEntity<>(body, headers), Map.class);
    }

    @Test
    void datVeThanhCongVaTinhGiamGiaGold() {
        // Khách STANDARD (id=2), suất chiếu 9 (giá 80.000, 100 ghế trống)
        ResponseEntity<Map> resStandard = postJson("/api/bookings",
                Map.of("customerId", 2, "showtimeId", 9, "quantity", 2));
        assertThat(resStandard.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resStandard.getBody().get("totalAmount")).isEqualTo(160000);
        assertThat(resStandard.getBody().get("status")).isEqualTo("CONFIRMED");
        assertThat((String) resStandard.getBody().get("paymentRef")).startsWith("PAY-");

        // Khách GOLD (id=1), suất chiếu 9 (giá 80.000), giảm 5%: 240.000 * 95 / 100 = 228.000
        ResponseEntity<Map> resGold = postJson("/api/bookings",
                Map.of("customerId", 1, "showtimeId", 9, "quantity", 3));
        assertThat(resGold.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resGold.getBody().get("totalAmount")).isEqualTo(228000);

        Integer seatsLeft = jdbc.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 9", Integer.class);
        assertThat(seatsLeft).isEqualTo(95);
    }

    @Test
    void loiValidationVaKhongTimThayVaKhongDuGhe() {
        // quantity = 6 -> 400 VALIDATION_FAILED
        ResponseEntity<Map> badQty = postJson("/api/bookings",
                Map.of("customerId", 2, "showtimeId", 9, "quantity", 6));
        assertThat(badQty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badQty.getBody().get("error")).isEqualTo("VALIDATION_FAILED");

        // Khách không tồn tại -> 404 NOT_FOUND
        ResponseEntity<Map> noCustomer = postJson("/api/bookings",
                Map.of("customerId", 9999, "showtimeId", 9, "quantity", 1));
        assertThat(noCustomer.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(noCustomer.getBody().get("error")).isEqualTo("NOT_FOUND");

        // Suất chiếu 10 có available_seats = 0 -> 409 NOT_ENOUGH_SEATS
        ResponseEntity<Map> noSeats = postJson("/api/bookings",
                Map.of("customerId", 2, "showtimeId", 10, "quantity", 1));
        assertThat(noSeats.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(noSeats.getBody().get("error")).isEqualTo("NOT_ENOUGH_SEATS");
    }

    @Test
    void thanhToanBiTuChoiThiDuLieuDuocHoanTac() {
        // Suất chiếu 14: giá 250.000, available_seats = 40.
        // Đặt 5 vé -> totalAmount = 1.250.000 > 1.000.000 -> FakePaymentGateway từ chối.
        int beforeBookings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = 14 AND status = 'CONFIRMED'",
                Integer.class);

        ResponseEntity<Map> res = postJson("/api/bookings",
                Map.of("customerId", 2, "showtimeId", 14, "quantity", 5));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
        assertThat(res.getBody().get("error")).isEqualTo("PAYMENT_FAILED");

        Integer seatsAfter = jdbc.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 14", Integer.class);
        int afterBookings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE showtime_id = 14 AND status = 'CONFIRMED'",
                Integer.class);

        assertThat(seatsAfter).isEqualTo(40);
        assertThat(afterBookings).isEqualTo(beforeBookings);
    }

    @Test
    void huyVeThanhCongVaChặnHuyLai() {
        // Tạo vé mới ở suất 9 (100 ghế)
        ResponseEntity<Map> created = postJson("/api/bookings",
                Map.of("customerId", 2, "showtimeId", 9, "quantity", 4));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Integer bookingId = (Integer) created.getBody().get("id");

        // Huỷ vé -> 200 CANCELLED, hoàn lại 4 ghế
        ResponseEntity<Map> cancelled = rest.postForEntity("/api/bookings/" + bookingId + "/cancel", null, Map.class);
        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody().get("status")).isEqualTo("CANCELLED");

        Integer seatsAfterCancel = jdbc.queryForObject(
                "SELECT available_seats FROM showtimes WHERE id = 9", Integer.class);
        assertThat(seatsAfterCancel).isEqualTo(100);

        // Huỷ lại lần nữa -> 409 INVALID_STATE
        ResponseEntity<Map> cancelAgain = rest.postForEntity("/api/bookings/" + bookingId + "/cancel", null, Map.class);
        assertThat(cancelAgain.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(cancelAgain.getBody().get("error")).isEqualTo("INVALID_STATE");

        // Huỷ vé không tồn tại -> 404 NOT_FOUND
        ResponseEntity<Map> notFound = rest.postForEntity("/api/bookings/9999/cancel", null, Map.class);
        assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void datVeDongThoiNhieuLuongLanThanhToanLoi() throws Exception {
        // Suất chiếu 7: giá 90.000, available_seats = 8.
        // Gửi 10 luồng đặt mỗi luồng 1 vé (tối đa chỉ 8 luồng thành công, 2 luồng 409 NOT_ENOUGH_SEATS).
        // Đồng thời gửi 4 luồng vào suất 14 (giá 250.000, 40 ghế) với quantity = 5 (vượt 1.000.000 -> 402)
        // và 6 luồng vào suất 14 với quantity = 2 (hợp lệ -> 201).
        int totalThreads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map>>> futures7 = new ArrayList<>();
        List<Future<ResponseEntity<Map>>> futures14Fail = new ArrayList<>();
        List<Future<ResponseEntity<Map>>> futures14Ok = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            futures7.add(pool.submit(task(ready, start, 2L, 7L, 1)));
        }
        for (int i = 0; i < 4; i++) {
            futures14Fail.add(pool.submit(task(ready, start, 2L, 14L, 5)));
        }
        for (int i = 0; i < 6; i++) {
            futures14Ok.add(pool.submit(task(ready, start, 2L, 14L, 2)));
        }

        ready.await();
        start.countDown();

        int ok7 = 0;
        int conflict7 = 0;
        for (Future<ResponseEntity<Map>> f : futures7) {
            ResponseEntity<Map> r = f.get();
            if (r.getStatusCode() == HttpStatus.CREATED) {
                ok7++;
            } else if (r.getStatusCode() == HttpStatus.CONFLICT) {
                conflict7++;
            }
        }
        assertThat(ok7).isEqualTo(8);
        assertThat(conflict7).isEqualTo(2);

        for (Future<ResponseEntity<Map>> f : futures14Fail) {
            ResponseEntity<Map> r = f.get();
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
            assertThat(r.getBody().get("error")).isEqualTo("PAYMENT_FAILED");
        }
        for (Future<ResponseEntity<Map>> f : futures14Ok) {
            ResponseEntity<Map> r = f.get();
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        }

        pool.shutdown();

        Integer seats7 = jdbc.queryForObject("SELECT available_seats FROM showtimes WHERE id = 7", Integer.class);
        Integer seats14 = jdbc.queryForObject("SELECT available_seats FROM showtimes WHERE id = 14", Integer.class);
        assertThat(seats7).isEqualTo(0);
        assertThat(seats14).isEqualTo(40 - 12);

        Integer nullRefCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE status = 'CONFIRMED' AND payment_ref IS NULL",
                Integer.class);
        assertThat(nullRefCount).isZero();
    }

    @Test
    void rangBuocDbChanAvailableSeatsAm() {
        assertThatThrownBy(() -> jdbc.update("UPDATE showtimes SET available_seats = -1 WHERE id = 1"))
                .isInstanceOf(DataAccessException.class);
    }

    private Callable<ResponseEntity<Map>> task(
            CountDownLatch ready, CountDownLatch start, Long customerId, Long showtimeId, int quantity) {
        return () -> {
            ready.countDown();
            start.await();
            return postJson("/api/bookings",
                    Map.of("customerId", customerId, "showtimeId", showtimeId, "quantity", quantity));
        };
    }
}
