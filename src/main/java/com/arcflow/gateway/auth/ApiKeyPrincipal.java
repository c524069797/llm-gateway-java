package com.arcflow.gateway.auth;

/** 通过鉴权的调用方身份；auth 关闭时为 anonymous（不限流） */
public record ApiKeyPrincipal(String key, String name, int rpm, int tpm, boolean anonymous) {

    public static final String REQUEST_ATTRIBUTE = "gw.principal";

    public static ApiKeyPrincipal anonymousPrincipal() {
        return new ApiKeyPrincipal("anonymous", "anonymous", Integer.MAX_VALUE, Integer.MAX_VALUE, true);
    }
}
