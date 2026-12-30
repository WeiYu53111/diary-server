package wy.diary.server.util;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class TokenInterceptor implements HandlerInterceptor {
    private final JwtUtil jwt;
    private final JdbcTemplate db;
    private final String androidOwner;

    public TokenInterceptor(JwtUtil jwt, JdbcTemplate db, @Value("${android.appid}") String androidOwner) {
        this.jwt = jwt;
        this.db = db;
        this.androidOwner = androidOwner;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
        String owner = null;
        if (token.matches("dev_[a-f0-9]{64}")) {
            if (authorizeDevice(DeviceDigest.digest(token))) owner = androidOwner;
        } else if (!token.isBlank() && !token.equals(androidOwner)) {
            try {
                String wx = jwt.getOpenidFromToken(token);
                if (wx != null && !wx.equalsIgnoreCase(androidOwner)) owner = wx;
            } catch (io.jsonwebtoken.JwtException | IllegalArgumentException ignored) {
                // Invalid or expired WeChat token.
            }
        }
        if (owner == null || owner.isBlank()) {
            response.setStatus(401);
            response.getWriter().write("Authorization header is missing or invalid.");
            return false;
        }
        request.setAttribute("openid",owner);
        return true;
    }

    private boolean authorizeDevice(byte[] digest) {
        Boolean renew = db.query("""
            SELECT valid_until <= UTC_TIMESTAMP()+INTERVAL 30 DAY FROM android_device
            WHERE owner=? AND token_hash=? AND valid_until>UTC_TIMESTAMP() AND revoked_at IS NULL
            """, rs -> rs.next() ? rs.getBoolean(1) : null, androidOwner,digest);
        if (renew == null) return false;
        if (!renew) return true;
        // 同一设备的并发请求只需续期一次，不能重新激活被撤销或已过期的凭据。
        int updated = db.update("""
            UPDATE android_device SET valid_until=UTC_TIMESTAMP()+INTERVAL 90 DAY
            WHERE owner=? AND token_hash=? AND revoked_at IS NULL
              AND valid_until>UTC_TIMESTAMP() AND valid_until<=UTC_TIMESTAMP()+INTERVAL 30 DAY
            """,androidOwner,digest);
        if (updated == 1) return true;
        return Boolean.TRUE.equals(db.query("""
            SELECT 1 FROM android_device WHERE owner=? AND token_hash=?
            AND valid_until>UTC_TIMESTAMP() AND revoked_at IS NULL
            """, rs -> { return rs.next(); }, androidOwner,digest));
    }
}
