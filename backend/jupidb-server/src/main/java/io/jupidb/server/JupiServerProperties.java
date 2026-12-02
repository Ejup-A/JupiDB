package io.jupidb.server;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jupidb")
public class JupiServerProperties {
    private String dataDir = "./data/jupidb";
    private String wireBind = "0.0.0.0";
    private int wirePort = 5433;
    private boolean wireEnabled = true;
    private int pageSize = 4096;
    private int bufferPoolPages = 256;
    private long walSegmentMaxBytes = 4L * 1024 * 1024;
    private boolean syncOnCommit = true;
    private long lockTimeoutMs = 5000;
    private long queryTimeoutMs = 30000;
    private int maxQueryRows = 5000;
    private int maxConnections = 128;
    private String corsAllowedOrigins = "http://localhost:3000,http://127.0.0.1:3000";
    private String adminPassword = "";
    private boolean requireAdminPassword = false;

    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public String getWireBind() { return wireBind; }
    public void setWireBind(String wireBind) { this.wireBind = wireBind; }
    public int getWirePort() { return wirePort; }
    public void setWirePort(int wirePort) { this.wirePort = wirePort; }
    public boolean isWireEnabled() { return wireEnabled; }
    public void setWireEnabled(boolean wireEnabled) { this.wireEnabled = wireEnabled; }
    public int getPageSize() { return pageSize; }
    public void setPageSize(int pageSize) { this.pageSize = pageSize; }
    public int getBufferPoolPages() { return bufferPoolPages; }
    public void setBufferPoolPages(int bufferPoolPages) { this.bufferPoolPages = bufferPoolPages; }
    public long getWalSegmentMaxBytes() { return walSegmentMaxBytes; }
    public void setWalSegmentMaxBytes(long walSegmentMaxBytes) { this.walSegmentMaxBytes = walSegmentMaxBytes; }
    public boolean isSyncOnCommit() { return syncOnCommit; }
    public void setSyncOnCommit(boolean syncOnCommit) { this.syncOnCommit = syncOnCommit; }
    public long getLockTimeoutMs() { return lockTimeoutMs; }
    public void setLockTimeoutMs(long lockTimeoutMs) { this.lockTimeoutMs = lockTimeoutMs; }
    public long getQueryTimeoutMs() { return queryTimeoutMs; }
    public void setQueryTimeoutMs(long queryTimeoutMs) { this.queryTimeoutMs = queryTimeoutMs; }
    public int getMaxQueryRows() { return maxQueryRows; }
    public void setMaxQueryRows(int maxQueryRows) { this.maxQueryRows = maxQueryRows; }
    public int getMaxConnections() { return maxConnections; }
    public void setMaxConnections(int maxConnections) { this.maxConnections = maxConnections; }
    public String getCorsAllowedOrigins() { return corsAllowedOrigins; }
    public void setCorsAllowedOrigins(String corsAllowedOrigins) { this.corsAllowedOrigins = corsAllowedOrigins; }
    public String getAdminPassword() { return adminPassword; }
    public void setAdminPassword(String adminPassword) { this.adminPassword = adminPassword; }
    public boolean isRequireAdminPassword() { return requireAdminPassword; }
    public void setRequireAdminPassword(boolean requireAdminPassword) { this.requireAdminPassword = requireAdminPassword; }
}
