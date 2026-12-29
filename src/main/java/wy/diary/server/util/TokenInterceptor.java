package wy.diary.server.util;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;

@Component
public class TokenInterceptor implements HandlerInterceptor {

    @Autowired
    private JwtUtil jwtUtil;
    
    // 保持旧版 Android 的数据归属，固定令牌不授予管理员权限。
    @Value("${android.appid}")
    private String androidToken;
    

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.getWriter().write("Authorization header is missing or invalid.");
            return false;
        }

        String token = authHeader.substring(7);
        
        if (!androidToken.isBlank() && androidToken.equals(token)) {
            request.setAttribute("openid", androidToken);
            return true;
        }
        
        // 普通用户 token 验证
        if (!jwtUtil.validateToken(token)) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.getWriter().write("Invalid token.");
            return false;
        }

        String openid = jwtUtil.getOpenidFromToken(token);
        request.setAttribute("openid", openid);
        return true;
    }
}
