package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务执行负载统计：按小时统计任务实例数量，并给出状态与任务类型的分布。
 */
public class JobExecutionLoadDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    private int hours;

    private ZonedDateTime startTime;

    private ZonedDateTime endTime;

    private long totalCount;

    private List<HourBucket> buckets = new ArrayList<>();

    public int getHours() {
        return hours;
    }

    public void setHours(int hours) {
        this.hours = hours;
    }

    public ZonedDateTime getStartTime() {
        return startTime;
    }

    public void setStartTime(ZonedDateTime startTime) {
        this.startTime = startTime;
    }

    public ZonedDateTime getEndTime() {
        return endTime;
    }

    public void setEndTime(ZonedDateTime endTime) {
        this.endTime = endTime;
    }

    public long getTotalCount() {
        return totalCount;
    }

    public void setTotalCount(long totalCount) {
        this.totalCount = totalCount;
    }

    public List<HourBucket> getBuckets() {
        return buckets;
    }

    public void setBuckets(List<HourBucket> buckets) {
        this.buckets = buckets;
    }

    /**
     * 单个小时内的任务实例统计。
     */
    public static class HourBucket implements Serializable {

        private static final long serialVersionUID = 1L;

        private ZonedDateTime start;

        private ZonedDateTime end;

        /** 小时标签，例如 10:00。 */
        private String label;

        private long total;

        /** 原始任务状态 -> 实例数量（不包含数量为 0 的状态）。 */
        private Map<String, Long> statusCounts = new LinkedHashMap<>();

        /** 原始任务类型 -> 实例数量（不包含数量为 0 的类型）。 */
        private Map<String, Long> typeCounts = new LinkedHashMap<>();

        public ZonedDateTime getStart() {
            return start;
        }

        public void setStart(ZonedDateTime start) {
            this.start = start;
        }

        public ZonedDateTime getEnd() {
            return end;
        }

        public void setEnd(ZonedDateTime end) {
            this.end = end;
        }

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label;
        }

        public long getTotal() {
            return total;
        }

        public void setTotal(long total) {
            this.total = total;
        }

        public Map<String, Long> getStatusCounts() {
            return statusCounts;
        }

        public void setStatusCounts(Map<String, Long> statusCounts) {
            this.statusCounts = statusCounts;
        }

        public Map<String, Long> getTypeCounts() {
            return typeCounts;
        }

        public void setTypeCounts(Map<String, Long> typeCounts) {
            this.typeCounts = typeCounts;
        }
    }
}
