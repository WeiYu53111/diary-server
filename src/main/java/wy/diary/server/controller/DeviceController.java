package wy.diary.server.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import wy.diary.server.model.ApiResponse;
import static wy.diary.server.util.DeviceDigest.digest;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;

@RestController
public class DeviceController {
    private final JdbcTemplate db;
    private final String owner;
    private final SecureRandom random = new SecureRandom();

    public DeviceController(JdbcTemplate db, @Value("${android.appid}") String owner) {
        this.db = db;
        this.owner = owner;
    }

    public record PairRequest(String code) {}

    @GetMapping("/auth/android/info")
    public Map<String,Object> info() {
        return ApiResponse.success(Map.of("service","diary-server","protocol",1));
    }

    @DeleteMapping("/api/android/device")
    public Map<String,Object> revoke(@RequestAttribute("openid") String authenticated,
                                     @RequestHeader(HttpHeaders.AUTHORIZATION) String header) {
        if (!owner.equals(authenticated) || !header.matches("Bearer dev_[a-f0-9]{64}"))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        int changed = db.update("""
            UPDATE android_device SET revoked_at=UTC_TIMESTAMP(),token_hash=NULL
            WHERE owner=? AND token_hash=? AND revoked_at IS NULL
            """,owner,digest(header.substring(7)));
        return ApiResponse.success(changed == 1);
    }

    @PostMapping("/auth/android/pair")
    public ResponseEntity<Map<String,Object>> pair(@RequestBody PairRequest request) {
        if (request.code() == null || !request.code().matches("[a-f0-9]{32}"))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = "dev_" + HexFormat.of().formatHex(bytes);
        // Compare and consume in a single statement, including concurrent submissions.
        int changed = db.update("""
            UPDATE android_device SET code_hash=NULL,token_hash=?,
              valid_until=UTC_TIMESTAMP()+INTERVAL 90 DAY
            WHERE owner=? AND code_hash=? AND code_until>UTC_TIMESTAMP()
              AND revoked_at IS NULL AND token_hash IS NULL
            """, digest(token), owner, digest(request.code()));
        if (changed != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(Map.of("owner",owner,"token",token)));
    }
}
