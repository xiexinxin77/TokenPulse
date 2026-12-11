package dev.tokenpulse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

@ConfigurationProperties
public class TokenPulseProperties {

    public static final String BEIJING_TIMEZONE_ID = "Asia/Shanghai";
    public static final ZoneId BEIJING_ZONE = ZoneId.of(BEIJING_TIMEZONE_ID);

    private String timezone = BEIJING_TIMEZONE_ID;
    private int retentionDays = 0;
    private Map<String, SourceProperties> sources = new LinkedHashMap<>();
    private IngestProperties ingest = new IngestProperties();
    private AnomalyProperties anomaly = new AnomalyProperties();
    private RuntimeProperties tokenpulse = new RuntimeProperties();

    public ZoneId zoneId() {
        return BEIJING_ZONE;
    }

    public String getTimezone() {
        return BEIJING_TIMEZONE_ID;
    }

    public void setTimezone(String timezone) {
        // Fixed to Beijing Time (Asia/Shanghai)
        this.timezone = BEIJING_TIMEZONE_ID;
    }

    public int getRetentionDays() {
        return retentionDays;
    }

    public void setRetentionDays(int retentionDays) {
        this.retentionDays = retentionDays;
    }

    public Map<String, SourceProperties> getSources() {
        return sources;
    }

    public void setSources(Map<String, SourceProperties> sources) {
        this.sources = sources;
    }

    public IngestProperties getIngest() {
        return ingest;
    }

    public void setIngest(IngestProperties ingest) {
        this.ingest = ingest;
    }

    public AnomalyProperties getAnomaly() {
        return anomaly;
    }

    public void setAnomaly(AnomalyProperties anomaly) {
        this.anomaly = anomaly;
    }

    public RuntimeProperties getTokenpulse() {
        return tokenpulse;
    }

    public void setTokenpulse(RuntimeProperties tokenpulse) {
        this.tokenpulse = tokenpulse;
    }

    public Path resolveDataDir() {
        return SourceProperties.expandHome(tokenpulse.getDataDir());
    }

    public static class IngestProperties {
        private boolean enabled = true;
        private int reconcileSeconds = 30;
        private int debounceMillis = 300;
        private int readerThreads = 2;
        private int tailTimeoutSeconds = 60;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getReconcileSeconds() {
            return reconcileSeconds;
        }

        public void setReconcileSeconds(int reconcileSeconds) {
            this.reconcileSeconds = reconcileSeconds;
        }

        public int getDebounceMillis() {
            return debounceMillis;
        }

        public void setDebounceMillis(int debounceMillis) {
            this.debounceMillis = debounceMillis;
        }

        public int getReaderThreads() {
            return readerThreads;
        }

        public void setReaderThreads(int readerThreads) {
            this.readerThreads = readerThreads;
        }

        public int getTailTimeoutSeconds() {
            return tailTimeoutSeconds;
        }

        public void setTailTimeoutSeconds(int tailTimeoutSeconds) {
            this.tailTimeoutSeconds = tailTimeoutSeconds;
        }
    }

    public static class AnomalyProperties {
        private boolean enabled = true;
        private SpikeProperties spike = new SpikeProperties();
        private WeekOverWeekProperties weekOverWeek = new WeekOverWeekProperties();
        private OutlierProperties outlier = new OutlierProperties();
        private CacheDropProperties cacheDrop = new CacheDropProperties();
        private ParseQualityProperties parseQuality = new ParseQualityProperties();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public SpikeProperties getSpike() {
            return spike;
        }

        public void setSpike(SpikeProperties spike) {
            this.spike = spike;
        }

        public WeekOverWeekProperties getWeekOverWeek() {
            return weekOverWeek;
        }

        public void setWeekOverWeek(WeekOverWeekProperties weekOverWeek) {
            this.weekOverWeek = weekOverWeek;
        }

        public OutlierProperties getOutlier() {
            return outlier;
        }

        public void setOutlier(OutlierProperties outlier) {
            this.outlier = outlier;
        }

        public CacheDropProperties getCacheDrop() {
            return cacheDrop;
        }

        public void setCacheDrop(CacheDropProperties cacheDrop) {
            this.cacheDrop = cacheDrop;
        }

        public ParseQualityProperties getParseQuality() {
            return parseQuality;
        }

        public void setParseQuality(ParseQualityProperties parseQuality) {
            this.parseQuality = parseQuality;
        }
    }

    public static class SpikeProperties {
        private double z = 3.0;
        private double criticalZ = 5.0;
        private long minTokens = 100_000L;
        private double minCostUsd = 1.0;
        private int baselineHours = 168;
        private int coldStartHours = 72;

        public double getZ() {
            return z;
        }

        public void setZ(double z) {
            this.z = z;
        }

        public double getCriticalZ() {
            return criticalZ;
        }

        public void setCriticalZ(double criticalZ) {
            this.criticalZ = criticalZ;
        }

        public long getMinTokens() {
            return minTokens;
        }

        public void setMinTokens(long minTokens) {
            this.minTokens = minTokens;
        }

        public double getMinCostUsd() {
            return minCostUsd;
        }

        public void setMinCostUsd(double minCostUsd) {
            this.minCostUsd = minCostUsd;
        }

        public int getBaselineHours() {
            return baselineHours;
        }

        public void setBaselineHours(int baselineHours) {
            this.baselineHours = baselineHours;
        }

        public int getColdStartHours() {
            return coldStartHours;
        }

        public void setColdStartHours(int coldStartHours) {
            this.coldStartHours = coldStartHours;
        }
    }

    public static class WeekOverWeekProperties {
        private double ratio = 2.0;
        private double minDeltaUsd = 5.0;
        private int coldStartDays = 8;

        public double getRatio() {
            return ratio;
        }

        public void setRatio(double ratio) {
            this.ratio = ratio;
        }

        public double getMinDeltaUsd() {
            return minDeltaUsd;
        }

        public void setMinDeltaUsd(double minDeltaUsd) {
            this.minDeltaUsd = minDeltaUsd;
        }

        public int getColdStartDays() {
            return coldStartDays;
        }

        public void setColdStartDays(int coldStartDays) {
            this.coldStartDays = coldStartDays;
        }
    }

    public static class OutlierProperties {
        private double p99Multiplier = 3.0;
        private int windowDays = 30;
        private int minSamples = 20;

        public double getP99Multiplier() {
            return p99Multiplier;
        }

        public void setP99Multiplier(double p99Multiplier) {
            this.p99Multiplier = p99Multiplier;
        }

        public int getWindowDays() {
            return windowDays;
        }

        public void setWindowDays(int windowDays) {
            this.windowDays = windowDays;
        }

        public int getMinSamples() {
            return minSamples;
        }

        public void setMinSamples(int minSamples) {
            this.minSamples = minSamples;
        }
    }

    public static class CacheDropProperties {
        private double dropPoints = 0.30;
        private long minTotalInput = 1_000_000L;
        private int baselineDays = 7;

        public double getDropPoints() {
            return dropPoints;
        }

        public void setDropPoints(double dropPoints) {
            this.dropPoints = dropPoints;
        }

        public long getMinTotalInput() {
            return minTotalInput;
        }

        public void setMinTotalInput(long minTotalInput) {
            this.minTotalInput = minTotalInput;
        }

        public int getBaselineDays() {
            return baselineDays;
        }

        public void setBaselineDays(int baselineDays) {
            this.baselineDays = baselineDays;
        }
    }

    public static class ParseQualityProperties {
        private double errorRatio = 0.01;
        private long minTotalLines = 10L;

        public double getErrorRatio() {
            return errorRatio;
        }

        public void setErrorRatio(double errorRatio) {
            this.errorRatio = errorRatio;
        }

        public long getMinTotalLines() {
            return minTotalLines;
        }

        public void setMinTotalLines(long minTotalLines) {
            this.minTotalLines = minTotalLines;
        }
    }

    public static class RuntimeProperties {
        private String dataDir = "~/.tokenpulse";
        private boolean openBrowser = true;
        private boolean singleInstanceLock = true;
        private AppProperties app = new AppProperties();
        private DuckDbProperties duckdb = new DuckDbProperties();

        public String getDataDir() {
            return dataDir;
        }

        public void setDataDir(String dataDir) {
            this.dataDir = dataDir;
        }

        public boolean isOpenBrowser() {
            return openBrowser;
        }

        public void setOpenBrowser(boolean openBrowser) {
            this.openBrowser = openBrowser;
        }

        public boolean isSingleInstanceLock() {
            return singleInstanceLock;
        }

        public void setSingleInstanceLock(boolean singleInstanceLock) {
            this.singleInstanceLock = singleInstanceLock;
        }

        /**
         * True when the browser should be opened automatically. App mode never opens a browser because the
         * native macOS shell shows the UI itself.
         */
        public boolean shouldOpenBrowser() {
            return openBrowser && !app.isEnabled();
        }

        public AppProperties getApp() {
            return app;
        }

        public void setApp(AppProperties app) {
            this.app = app;
        }

        public DuckDbProperties getDuckdb() {
            return duckdb;
        }

        public void setDuckdb(DuckDbProperties duckdb) {
            this.duckdb = duckdb;
        }
    }

    /**
     * Settings used when the backend runs as a child process of the native macOS app shell.
     */
    public static class AppProperties {
        /** Enables app mode: no browser, token-protected HTTP, app.json handshake file. */
        private boolean enabled = false;
        /** PID of the shell process. When it exits the backend exits too. 0 disables the watchdog. */
        private long parentPid = 0L;
        /** Seconds between parent liveness checks. */
        private int parentCheckSeconds = 2;
        /** Fall back to a random free port when server.port is already taken. */
        private boolean portFallback = true;
        /** Reconcile interval while the app window is closed. */
        private int backgroundReconcileSeconds = 120;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getParentPid() {
            return parentPid;
        }

        public void setParentPid(long parentPid) {
            this.parentPid = parentPid;
        }

        public int getParentCheckSeconds() {
            return parentCheckSeconds;
        }

        public void setParentCheckSeconds(int parentCheckSeconds) {
            this.parentCheckSeconds = parentCheckSeconds;
        }

        public boolean isPortFallback() {
            return portFallback;
        }

        public void setPortFallback(boolean portFallback) {
            this.portFallback = portFallback;
        }

        public int getBackgroundReconcileSeconds() {
            return backgroundReconcileSeconds;
        }

        public void setBackgroundReconcileSeconds(int backgroundReconcileSeconds) {
            this.backgroundReconcileSeconds = backgroundReconcileSeconds;
        }
    }

    /**
     * Optional embedded DuckDB limits. Empty / 0 keeps DuckDB defaults.
     */
    public static class DuckDbProperties {
        /** DuckDB memory_limit, e.g. "256MB". Blank keeps the DuckDB default (80% of RAM). */
        private String memoryLimit = "";
        /** DuckDB worker threads. 0 keeps the DuckDB default (all cores). */
        private int threads = 0;

        public String getMemoryLimit() {
            return memoryLimit;
        }

        public void setMemoryLimit(String memoryLimit) {
            this.memoryLimit = memoryLimit;
        }

        public int getThreads() {
            return threads;
        }

        public void setThreads(int threads) {
            this.threads = threads;
        }
    }
}
