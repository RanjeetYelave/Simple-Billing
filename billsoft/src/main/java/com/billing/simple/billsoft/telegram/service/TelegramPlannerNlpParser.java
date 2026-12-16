package com.billing.simple.billsoft.telegram.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Natural-language parser for Telegram Planner operations across Tasks, Reminders,
 * Money (Income/Expense/Transfer/Balance/Summary), Goals/Habits, and Notes.
 */
public class TelegramPlannerNlpParser {

    public enum Intent {
        BALANCE_QUERY,
        MONTHLY_SUMMARY,
        LIST_TASKS,
        COMPLETE_TASK,
        MOVE_TASK,
        CREATE_TASK,
        CREATE_NOTE,
        EXPENSE,
        INCOME,
        TRANSFER,
        HABIT_CHECKIN
    }

    public static class ParsedCommand {
        public final Intent intent;
        public final BigDecimal amount;
        public final String title;
        public final String category;
        public final String accountHint;
        public final String toAccountHint;
        public final LocalDate dueDate;
        public final boolean needsConfirmation;

        public ParsedCommand(Intent intent, BigDecimal amount, String title, String category,
                             String accountHint, String toAccountHint, LocalDate dueDate, boolean needsConfirmation) {
            this.intent = intent;
            this.amount = amount;
            this.title = title;
            this.category = category;
            this.accountHint = accountHint;
            this.toAccountHint = toAccountHint;
            this.dueDate = dueDate;
            this.needsConfirmation = needsConfirmation;
        }
    }

    private static final Pattern TRANSFER_PATTERN = Pattern.compile(
            "^(?:transfer|move|send)\\s+(?:₹|rs\\.?|inr)?\\s*([\\d,]+(?:\\.\\d{1,2})?)\\s+from\\s+([a-zA-Z0-9 _-]+?)\\s+to\\s+([a-zA-Z0-9 _-]+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern INCOME_ADD_PATTERN = Pattern.compile(
            "^(?:add|received?|got|credit|income)\\s+(?:₹|rs\\.?|inr)?\\s*([\\d,]+(?:\\.\\d{1,2})?)\\s+(.+?)\\s+(?:to|into|in)\\s+([a-zA-Z0-9 _-]+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern EXPENSE_SPENT_FROM_ON_PATTERN = Pattern.compile(
            "^(?:i\\s+)?(?:spent|paid|expense)\\s+(?:₹|rs\\.?|inr)?\\s*([\\d,]+(?:\\.\\d{1,2})?)\\s+(?:from|via|using)\\s+([a-zA-Z0-9 _-]+?)\\s+(?:on|for)\\s+(.+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern EXPENSE_SPENT_ON_FROM_PATTERN = Pattern.compile(
            "^(?:i\\s+)?(?:spent|paid|expense)\\s+(?:₹|rs\\.?|inr)?\\s*([\\d,]+(?:\\.\\d{1,2})?)\\s+(?:on|for)\\s+(.+?)\\s+(?:from|via|using)\\s+([a-zA-Z0-9 _-]+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BALANCE_QUERY_PATTERN = Pattern.compile(
            "^(?:what\\s+is\\s+my\\s+|show\\s+|check\\s+)?(?:current\\s+)?(?:([a-zA-Z0-9 _-]+?)\\s+)?balances?\\s*[?]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MONTHLY_SUMMARY_PATTERN = Pattern.compile(
            "^(?:show|view|get)?\\s*(?:this\\s+month(?:'s)?|monthly)\\s+(?:expenses?|spending|money\\s+summary|summary)\\s*[?]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern LIST_TASKS_PATTERN = Pattern.compile(
            "^(?:show|list|view)?\\s*(?:my\\s+)?(?:pending|open|active)\\s+tasks?\\s*[?]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMPLETE_TASK_PATTERN = Pattern.compile(
            "^(?:mark|complete|finish|done)\\s+(?:the\\s+)?(.+?)(?:\\s+as\\s+done|\\s+task)?\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MOVE_TASK_PATTERN = Pattern.compile(
            "^move\\s+(?:task\\s+)?(.+?)\\s+to\\s+(backlog|to\\s*do|todo|in\\s*progress|done)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CREATE_TASK_PATTERN = Pattern.compile(
            "^(?:create|add|new)\\s+(?:a\\s+)?task\\s+(?:to\\s+)?(.+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CREATE_NOTE_PATTERN = Pattern.compile(
            "^(?:create|add|new)\\s+(?:a\\s+)?note\\s+(?:about\\s+|on\\s+)?(.+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern HABIT_CHECKIN_PATTERN = Pattern.compile(
            "^(?:check\\s*in|done\\s+habit|habit)\\s+(.+?)\\s*[.?!]?$",
            Pattern.CASE_INSENSITIVE);

    public ParsedCommand parse(String rawText) {
        if (rawText == null) return null;
        String text = rawText.trim();
        if (text.isEmpty() || text.startsWith("/")) return null;

        Matcher m;

        m = TRANSFER_PATTERN.matcher(text);
        if (m.matches()) {
            BigDecimal amt = parseAmount(m.group(1));
            if (amt != null && amt.compareTo(BigDecimal.ZERO) > 0) {
                return new ParsedCommand(Intent.TRANSFER, amt, "Transfer", "Transfer",
                        m.group(2).trim(), m.group(3).trim(), LocalDate.now(), true);
            }
        }

        m = INCOME_ADD_PATTERN.matcher(text);
        if (m.matches()) {
            BigDecimal amt = parseAmount(m.group(1));
            if (amt != null && amt.compareTo(BigDecimal.ZERO) > 0) {
                String title = m.group(2).trim();
                return new ParsedCommand(Intent.INCOME, amt, title, title,
                        m.group(3).trim(), null, LocalDate.now(), true);
            }
        }

        m = EXPENSE_SPENT_FROM_ON_PATTERN.matcher(text);
        if (m.matches()) {
            BigDecimal amt = parseAmount(m.group(1));
            if (amt != null && amt.compareTo(BigDecimal.ZERO) > 0) {
                String cat = m.group(3).trim();
                return new ParsedCommand(Intent.EXPENSE, amt, cat, cat,
                        m.group(2).trim(), null, LocalDate.now(), true);
            }
        }

        m = EXPENSE_SPENT_ON_FROM_PATTERN.matcher(text);
        if (m.matches()) {
            BigDecimal amt = parseAmount(m.group(1));
            if (amt != null && amt.compareTo(BigDecimal.ZERO) > 0) {
                String cat = m.group(2).trim();
                return new ParsedCommand(Intent.EXPENSE, amt, cat, cat,
                        m.group(3).trim(), null, LocalDate.now(), true);
            }
        }

        if (MONTHLY_SUMMARY_PATTERN.matcher(text).matches()) {
            return new ParsedCommand(Intent.MONTHLY_SUMMARY, null, null, null, null, null, LocalDate.now(), false);
        }

        m = BALANCE_QUERY_PATTERN.matcher(text);
        if (m.matches()) {
            String acct = m.group(1) != null ? m.group(1).trim() : null;
            if (acct != null && (acct.equalsIgnoreCase("my") || acct.equalsIgnoreCase("account"))) acct = null;
            return new ParsedCommand(Intent.BALANCE_QUERY, null, null, null, acct, null, null, false);
        }

        if (LIST_TASKS_PATTERN.matcher(text).matches()) {
            return new ParsedCommand(Intent.LIST_TASKS, null, null, null, null, null, null, false);
        }

        m = CREATE_TASK_PATTERN.matcher(text);
        if (m.matches()) {
            String body = m.group(1).trim();
            LocalDate due = null;
            String lower = body.toLowerCase(Locale.ROOT);
            if (lower.endsWith(" tomorrow")) {
                due = LocalDate.now().plusDays(1);
                body = body.substring(0, body.length() - " tomorrow".length()).trim();
            } else if (lower.endsWith(" today")) {
                due = LocalDate.now();
                body = body.substring(0, body.length() - " today".length()).trim();
            }
            return new ParsedCommand(Intent.CREATE_TASK, null, body, null, null, null, due, false);
        }

        m = MOVE_TASK_PATTERN.matcher(text);
        if (m.matches()) {
            String title = m.group(1).trim();
            String stage = m.group(2).trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "_");
            if ("TODO".equals(stage)) stage = "TO_DO";
            if (!title.isEmpty()) {
                return new ParsedCommand(Intent.MOVE_TASK, null, title, stage, null, null, null, false);
            }
        }

        m = COMPLETE_TASK_PATTERN.matcher(text);
        if (m.matches()) {
            String title = m.group(1).trim();
            if (!title.isEmpty()) {
                return new ParsedCommand(Intent.COMPLETE_TASK, null, title, null, null, null, null, false);
            }
        }

        m = CREATE_NOTE_PATTERN.matcher(text);
        if (m.matches()) {
            String content = m.group(1).trim();
            return new ParsedCommand(Intent.CREATE_NOTE, null, content, null, null, null, null, false);
        }

        m = HABIT_CHECKIN_PATTERN.matcher(text);
        if (m.matches()) {
            return new ParsedCommand(Intent.HABIT_CHECKIN, null, m.group(1).trim(), null, null, null, LocalDate.now(), false);
        }

        return null;
    }

    private BigDecimal parseAmount(String raw) {
        if (raw == null) return null;
        try {
            return new BigDecimal(raw.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
