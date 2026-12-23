package dev.ledgerline.api;

import dev.ledgerline.agent.AgentTokens;
import dev.ledgerline.merchant.Merchants;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Works out who is calling, and rejects anyone without a valid key. Each group
 * of URLs accepts only its own kind of key, so an agent's token is useless on
 * the wallet URLs that create tokens and approve payments.
 */
@Component
class ApiKeyInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    static final String MERCHANT_ID = "merchantId";
    static final String WALLET_ID = "walletId";
    static final String AGENT_TOKEN_ID = "agentTokenId";

    private final Merchants merchants;
    private final AgentTokens agentTokens;

    ApiKeyInterceptor(Merchants merchants, AgentTokens agentTokens) {
        this.merchants = merchants;
        this.agentTokens = agentTokens;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/v1/**", "/wallet/v1/**", "/agent/v1/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getRequestURI();
        String header = request.getHeader("Authorization");
        if (path.startsWith("/wallet/")) {
            identify(request, WALLET_ID, agentTokens.walletForHeader(header));
        } else if (path.startsWith("/agent/")) {
            identify(request, AGENT_TOKEN_ID, agentTokens.idForHeader(header));
        } else {
            identify(request, MERCHANT_ID, merchants.idForHeader(header));
        }
        return true;
    }

    private static void identify(HttpServletRequest request, String attribute, Optional<String> id) {
        request.setAttribute(attribute, id.orElseThrow(ApiException::unauthorized));
    }
}
