package com.paicli.mcp.oauth;

/** Pre-registered public client. A zero callback port requests an ephemeral port. */
public class McpOAuthConfig {
    private String clientId;
    private String scope;
    private int callbackPort;

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }
    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }
    public int getCallbackPort() { return callbackPort; }
    public void setCallbackPort(int callbackPort) { this.callbackPort = callbackPort; }
}
