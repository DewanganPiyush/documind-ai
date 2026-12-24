package com.documind.dashboard;

import com.documind.auth.AuthenticatedUser;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.dashboard.dto.DashboardSummaryResponse;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST endpoint providing aggregated user-scoped document and conversation statistics. */
@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    /** {@code 200 OK} with {@link DashboardSummaryResponse} for the authenticated user. */
    @GetMapping("/summary")
    public DashboardSummaryResponse getSummary(@AuthenticationPrincipal AuthenticatedUser me) {
        return dashboardService.getSummary(requireUserId(me));
    }

    private static UUID requireUserId(AuthenticatedUser me) {
        if (me == null) {
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        return me.id();
    }
}
