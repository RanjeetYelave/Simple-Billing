package com.billing.simple.billsoft.licensing.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Single signed customer notification/reminder message.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CustomerMessage {

    private String messageId;
    private String title;
    private String body;
    private String priority;
    private Instant createdAt;
    private Instant publishAt;
    private Instant expiresAt;
    private Integer schemaVersion;
    private Boolean active;
    private String signature;
    private boolean read;

    public CustomerMessage() {
    }

    public CustomerMessage(String messageId, String title, String body, Instant createdAt, String signature) {
        this.messageId = messageId;
        this.title = title;
        this.body = body;
        this.createdAt = createdAt;
        this.signature = signature;
        this.read = false;
    }

    public String getPriority() {
        return priority;
    }

    public void setPriority(String priority) {
        this.priority = priority;
    }

    public Instant getPublishAt() {
        return publishAt;
    }

    public void setPublishAt(Instant publishAt) {
        this.publishAt = publishAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Integer getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(Integer schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public Boolean getActive() {
        return active;
    }

    public void setActive(Boolean active) {
        this.active = active;
    }

    public String getEffectivePriority() {
        if (priority == null || priority.isBlank()) return "NORMAL";
        String up = priority.trim().toUpperCase(java.util.Locale.ROOT);
        if ("URGENT".equals(up) || "CRITICAL".equals(up)) return "URGENT";
        if ("IMPORTANT".equals(up) || "HIGH".equals(up) || "WARNING".equals(up)) return "IMPORTANT";
        return "NORMAL";
    }

    public boolean isCurrentlyEligible(Instant now) {
        Instant checkAt = now != null ? now : Instant.now();
        if (Boolean.FALSE.equals(active)) return false;
        if (publishAt != null && publishAt.isAfter(checkAt)) return false;
        if (expiresAt != null && !expiresAt.isAfter(checkAt)) return false;
        return true;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public String getSignature() {
        return signature;
    }

    public void setSignature(String signature) {
        this.signature = signature;
    }

    public boolean isRead() {
        return read;
    }

    public void setRead(boolean read) {
        this.read = read;
    }
}
