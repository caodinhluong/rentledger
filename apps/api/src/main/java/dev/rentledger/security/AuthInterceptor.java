package dev.rentledger.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Optional;

@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String ATTR_PRINCIPAL = "authPrincipal";
    private final AuthService authService;

    public AuthInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }

        RequireRole reqRole = hm.getMethodAnnotation(RequireRole.class);
        if (reqRole == null) {
            reqRole = hm.getBeanType().getAnnotation(RequireRole.class);
        }
        if (reqRole == null) {
            return true;
        }

        String header = request.getHeader("Authorization");
        String token = (header != null && header.startsWith("Bearer ")) ? header.substring(7).trim() : null;
        if (token == null || token.isBlank()) {
            token = request.getParameter("token"); // Optional query token for CSV downloads
        }

        Optional<AuthPrincipal> principalOpt = token != null ? authService.parseAccessToken(token) : Optional.empty();
        if (principalOpt.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Authentication required\"}");
            return false;
        }

        AuthPrincipal principal = principalOpt.get();
        if (!principal.hasAtLeast(reqRole.value())) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"Requires " + reqRole.value() + " role or higher\"}");
            return false;
        }

        request.setAttribute(ATTR_PRINCIPAL, principal);
        return true;
    }
}
