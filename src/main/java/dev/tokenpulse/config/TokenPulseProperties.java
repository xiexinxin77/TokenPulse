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
        private SpikeProperties spike = new SpikeProperties();
        private WeekOverWeekProperties weekOverWeek = new WeekOverWeekProperties();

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
    }

    public static class SpikeProperties {
        private double z = 3.0;
        private long minTokens = 100_000L;
        private double minCostUsd = 1.0;

        public double getZ() {
            return z;
        }

        public void setZ(double z) {
            this.z = z;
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
    }

    public static class WeekOverWeekProperties {
        private double ratio = 2.0;
        private double minDeltaUsd = 5.0;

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
    }

    public static class RuntimeProperties {
        private String dataDir = "~/.tokenpulse";
        private boolean openBrowser = true;
        private boolean singleInstanceLock = true;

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
    }
}
