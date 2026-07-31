package com.arcflow.gateway.resilience;

public class GatewayUpstreamException extends RuntimeException {

    public GatewayUpstreamException(String message) {
        super(message);
    }
}
