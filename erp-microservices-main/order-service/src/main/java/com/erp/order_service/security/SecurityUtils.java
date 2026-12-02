package com.erp.order_service.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

public class SecurityUtils {

    private SecurityUtils() {}

    public static String getCallerEmail(Authentication auth) {
        return auth.getName();
    }

    public static boolean isAdmin(Authentication auth) {
        return auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
    }

    public static void requireOwnerOrAdmin(Authentication auth, String ownerEmail) {
        if (!isAdmin(auth) && !getCallerEmail(auth).equals(ownerEmail)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Access denied: you do not own this resource");
        }
    }
}
