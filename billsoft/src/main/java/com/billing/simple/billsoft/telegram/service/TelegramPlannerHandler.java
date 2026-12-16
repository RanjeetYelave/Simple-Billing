package com.billing.simple.billsoft.telegram.service;

import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.service.*;
import com.billing.simple.billsoft.telegram.client.TelegramApiClient;
import com.billing.simple.billsoft.telegram.entities.TelegramAuthorizedUser;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TelegramPlannerHandler {

    private final TelegramApiClient apiClient;
    private final TelegramSecurityManager securityManager;
    private final TelegramSessionManager sessionManager;
    private final ReminderService reminderService;
    private final PlannerMoneyService moneyService;
    private final GoalService goalService;
    private final NoteService noteService;
    private final TelegramPlannerNlpParser nlpParser = new TelegramPlannerNlpParser();
    private final Map<String, TelegramPlannerNlpParser.ParsedCommand> pendingNlCommands = new ConcurrentHashMap<>();

    public TelegramPlannerHandler(
            TelegramApiClient apiClient,
            TelegramSecurityManager securityManager,
            TelegramSessionManager sessionManager,
            ReminderService reminderService,
            PlannerMoneyService moneyService,
            GoalService goalService,
            NoteService noteService) {
        this.apiClient = apiClient;
        this.securityManager = securityManager;
        this.sessionManager = sessionManager;
        this.reminderService = reminderService;
        this.moneyService = moneyService;
        this.goalService = goalService;
        this.noteService = noteService;
    }

    private <T> T withFirm(Long firmId, java.util.concurrent.Callable<T> action) throws Exception {
        Long prev = TenantContext.getCurrentFirmId();
        try {
            TenantContext.setCurrentFirmId(firmId);
            return action.call();
        } finally {
            if (prev != null) TenantContext.setCurrentFirmId(prev);
            else TenantContext.clear();
        }
    }

    public boolean requireFirmAuth(Long chatId, Long userId, Long firmId, String botToken) throws Exception {
        if (!securityManager.isFirmAuthorized(userId, firmId)) {
            apiClient.sendMessage(botToken, chatId,
                    "🔒 *Firm Financial Access Denied*\nYour Telegram account is not authorized for Firm #" + firmId +
                            ". Ask the desktop owner to grant firm access in Settings → Telegram.",
                    "Markdown", null);
            return false;
        }
        return true;
    }

    public void sendPlannerMainMenu(Long chatId, Long userId, String botToken) throws Exception {
        boolean alertsOn = securityManager.getUser(userId).map(TelegramAuthorizedUser::isPlannerNotificationsEnabled).orElse(false);
        Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                List.of(Map.of("text", "📋 Tasks & Reminders", "callback_data", "PL_TASKS"),
                        Map.of("text", "💰 Money & Accounts", "callback_data", "PL_MONEY")),
                List.of(Map.of("text", "🎯 Goals & Habits", "callback_data", "PL_GOALS"),
                        Map.of("text", "📝 Notes", "callback_data", "PL_NOTES")),
                List.of(Map.of("text", alertsOn ? "🔔 Due Alerts: ON" : "🔕 Due Alerts: OFF", "callback_data", "PL_ALERTS_TOGGLE")),
                List.of(Map.of("text", "🔙 Back to Menu", "callback_data", "NAV_MENU"))
        ));
        apiClient.sendMessage(botToken, chatId,
                "📋 *RupeeCRM Planner*\nChoose a section (Tasks, Money, Goals, or Notes):",
                "Markdown", kb);
    }

    public boolean handleCallback(Long chatId, Long userId, Long firmId, String data, String botToken) throws Exception {
        if ("M_PLANNER".equals(data) || "PL_MENU".equals(data)) {
            sendPlannerMainMenu(chatId, userId, botToken);
            return true;
        }
        if ("PL_ALERTS_TOGGLE".equals(data)) {
            boolean next = securityManager.togglePlannerNotifications(userId);
            apiClient.sendMessage(botToken, chatId,
                    next ? "🔔 Planner due-reminder Telegram alerts enabled." : "🔕 Planner due-reminder Telegram alerts disabled.",
                    null, null);
            sendPlannerMainMenu(chatId, userId, botToken);
            return true;
        }

        // ── TASKS ──
        if ("PL_TASKS".equals(data) || "PL_TASK_NEW".equals(data) || "PL_REM_NEW".equals(data)
                || "PL_TASK_LIST".equals(data) || "PL_REM_LIST".equals(data)
                || data.startsWith("PL_TASK_MOVE|") || data.startsWith("PL_TASK_DONE|")
                || data.startsWith("PL_TASK_ARCH|") || data.startsWith("PL_TASK_DEL|")) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;
        }
        if ("PL_TASKS".equals(data)) {
            Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                    List.of(Map.of("text", "➕ Create Task", "callback_data", "PL_TASK_NEW"),
                            Map.of("text", "⏰ Create Reminder", "callback_data", "PL_REM_NEW")),
                    List.of(Map.of("text", "📋 Active Tasks", "callback_data", "PL_TASK_LIST"),
                            Map.of("text", "🔔 View Reminders", "callback_data", "PL_REM_LIST")),
                    List.of(Map.of("text", "🔙 Planner", "callback_data", "PL_MENU"))
            ));
            apiClient.sendMessage(botToken, chatId, "📋 *Tasks & Reminders*", "Markdown", kb);
            return true;
        }
        if ("PL_TASK_NEW".equals(data)) {
            sessionManager.setConversationState(chatId, "PL_AWAITING_TASK_INPUT");
            apiClient.sendMessage(botToken, chatId, "📝 Send task title (optional: `| YYYY-MM-DD | HIGH`), e.g.:\n`Complete API review | 2026-12-12 | HIGH`", "Markdown", null);
            return true;
        }
        if ("PL_REM_NEW".equals(data)) {
            sessionManager.setConversationState(chatId, "PL_AWAITING_REM_INPUT");
            apiClient.sendMessage(botToken, chatId, "⏰ Send reminder title (optional: `| YYYY-MM-DD | HIGH`), e.g.:\n`Call CA | 2026-12-15 | HIGH`", "Markdown", null);
            return true;
        }
        if ("PL_TASK_LIST".equals(data) || "PL_REM_LIST".equals(data)) {
            boolean remOnly = "PL_REM_LIST".equals(data);
            List<Reminder> items = withFirm(firmId, () -> reminderService.getActiveByFirm(firmId)).stream()
                    .filter(r -> !r.isArchived())
                    .filter(r -> remOnly ? "reminder".equalsIgnoreCase(r.getType()) : !"reminder".equalsIgnoreCase(r.getType()))
                    .limit(8)
                    .toList();
            if (items.isEmpty()) {
                apiClient.sendMessage(botToken, chatId, remOnly ? "No active reminders." : "No active tasks.", null, null);
                return true;
            }
            List<List<Map<String, Object>>> rows = new ArrayList<>();
            StringBuilder sb = new StringBuilder(remOnly ? "🔔 *Active Reminders*\n\n" : "📋 *Active Tasks*\n\n");
            for (Reminder r : items) {
                String st = r.getStatus() != null ? r.getStatus() : "TO_DO";
                sb.append("• *").append(r.getTitle()).append("* [`").append(st).append("`]");
                if (r.getDueDate() != null) sb.append(" • Due: ").append(r.getDueDate().toLocalDate());
                sb.append("\n");
                String next = "BACKLOG".equals(st) ? "TO_DO" : ("TO_DO".equals(st) ? "IN_PROGRESS" : "DONE");
                List<Map<String, Object>> row = new ArrayList<>();
                row.add(Map.of("text", "→ " + next + ": " + truncate(r.getTitle(), 12), "callback_data", "PL_TASK_MOVE|" + r.getId() + "|" + next));
                if (!"DONE".equals(st)) {
                    row.add(Map.of("text", "✓ Done", "callback_data", "PL_TASK_DONE|" + r.getId()));
                }
                row.add(Map.of("text", "📦", "callback_data", "PL_TASK_ARCH|" + r.getId()));
                row.add(Map.of("text", "🗑", "callback_data", "PL_TASK_DEL|" + r.getId()));
                rows.add(row);
            }
            rows.add(List.of(Map.of("text", "🔙 Tasks", "callback_data", "PL_TASKS")));
            apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", Map.of("inline_keyboard", rows));
            return true;
        }
        if (data.startsWith("PL_TASK_MOVE|")) {
            String[] parts = data.split("\\|");
            Long id = Long.parseLong(parts[1]);
            String next = parts[2];
            Reminder moved = withFirm(firmId, () -> reminderService.moveTask(id, next, null));
            apiClient.sendMessage(botToken, chatId, "✅ Updated *" + moved.getTitle() + "* → `" + moved.getStatus() + "`", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_TASK_DONE|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Reminder done = withFirm(firmId, () -> reminderService.markDone(id));
            apiClient.sendMessage(botToken, chatId, "✅ Marked done: *" + done.getTitle() + "*", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_TASK_ARCH|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Reminder arch = withFirm(firmId, () -> reminderService.setArchived(id, true));
            apiClient.sendMessage(botToken, chatId, "📦 Archived: *" + arch.getTitle() + "*", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_TASK_DEL|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            boolean deleted = withFirm(firmId, () -> reminderService.delete(id));
            apiClient.sendMessage(botToken, chatId, deleted ? "🗑 Task deleted." : "Task not found.", null, null);
            return true;
        }

        // ── MONEY (Explicit Firm Authorization Required) ──
        if (data.startsWith("PL_MON") || "PL_MONEY".equals(data) || "PL_EXP".equals(data) || "PL_SAV".equals(data)
                || data.startsWith("PL_NL_")) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;

            if ("PL_MONEY".equals(data)) {
                Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                        List.of(Map.of("text", "➕ Record Income", "callback_data", "PL_MON_INC"),
                                Map.of("text", "💸 Record Expense", "callback_data", "PL_EXP")),
                        List.of(Map.of("text", "⇄ Transfer", "callback_data", "PL_MON_TRF"),
                                Map.of("text", "🏦 Accounts", "callback_data", "PL_MON_BAL")),
                        List.of(Map.of("text", "📊 Monthly Summary", "callback_data", "PL_MON_SUM"),
                                Map.of("text", "📜 Recent Txns", "callback_data", "PL_MON_TXN")),
                        List.of(Map.of("text", "🔁 Recurring", "callback_data", "PL_MON_REC"),
                                Map.of("text", "➕ New Account", "callback_data", "PL_MON_ACCT_NEW")),
                        List.of(Map.of("text", "🔙 Planner", "callback_data", "PL_MENU"))
                ));
                apiClient.sendMessage(botToken, chatId, "💰 *Money Management*", "Markdown", kb);
                return true;
            }
            if ("PL_MON_SUM".equals(data)) {
                sendMonthlySummary(chatId, firmId, botToken);
                return true;
            }
            if ("PL_MON_ACCT_NEW".equals(data)) {
                sessionManager.setConversationState(chatId, "PL_AWAITING_ACCT_INPUT");
                apiClient.sendMessage(botToken, chatId, "🏦 Send `<Name> | <BANK|CASH|INVESTMENT> | <OpeningBalance>`, e.g.:\n`HDFC Savings | BANK | 25000`", "Markdown", null);
                return true;
            }
            if (data.startsWith("PL_MON_ACCT_ARCH|")) {
                Long id = Long.parseLong(data.split("\\|")[1]);
                PlannerAccount arch = withFirm(firmId, () -> moneyService.setAccountArchived(id, true));
                apiClient.sendMessage(botToken, chatId, "📦 Archived account: *" + arch.getName() + "*", "Markdown", null);
                return true;
            }
            if ("PL_MON_INC".equals(data)) {
                sessionManager.setConversationState(chatId, "PL_AWAITING_INCOME");
                apiClient.sendMessage(botToken, chatId, "➕ Send `<amount> <description> [@Account]`, e.g.:\n`25000 Salary @HDFC`", "Markdown", null);
                return true;
            }
            if ("PL_MON_TRF".equals(data)) {
                sessionManager.setConversationState(chatId, "PL_AWAITING_TRANSFER");
                apiClient.sendMessage(botToken, chatId, "⇄ Send `<amount> <FromAccount> -> <ToAccount>`, e.g.:\n`5000 HDFC -> Cash`", "Markdown", null);
                return true;
            }
            if ("PL_MON_BAL".equals(data)) {
                sendAccountBalances(chatId, firmId, botToken);
                return true;
            }
            if ("PL_MON_TXN".equals(data)) {
                List<PlannerTransaction> txns = withFirm(firmId, () -> moneyService.listTransactions(firmId, null, null, null, null))
                        .stream().limit(8).toList();
                if (txns.isEmpty()) {
                    apiClient.sendMessage(botToken, chatId, "No transactions recorded yet.", null, null);
                    return true;
                }
                StringBuilder sb = new StringBuilder("📜 *Recent Transactions*\n\n");
                List<List<Map<String, Object>>> rows = new ArrayList<>();
                for (PlannerTransaction t : txns) {
                    sb.append("• ").append(t.getTransactionDate()).append(" `").append(t.getType()).append("` *")
                            .append(t.getTitle()).append("* — ₹").append(t.getAmount()).append("\n");
                    rows.add(List.of(Map.of("text", "🗑 Del: " + truncate(t.getTitle(), 20) + " (₹" + t.getAmount() + ")", "callback_data", "PL_MON_TXN_DEL|" + t.getId())));
                }
                rows.add(List.of(Map.of("text", "🔙 Money", "callback_data", "PL_MONEY")));
                apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", Map.of("inline_keyboard", rows));
                return true;
            }
            if (data.startsWith("PL_MON_TXN_DEL|")) {
                Long id = Long.parseLong(data.split("\\|")[1]);
                boolean del = withFirm(firmId, () -> moneyService.deleteTransaction(id));
                apiClient.sendMessage(botToken, chatId, del ? "🗑 Transaction deleted." : "Transaction not found.", null, null);
                return true;
            }
            if ("PL_MON_REC".equals(data)) {
                List<PlannerRecurringRule> rules = withFirm(firmId, () -> moneyService.listRecurringRules(firmId));
                List<List<Map<String, Object>>> rows = new ArrayList<>();
                rows.add(List.of(Map.of("text", "➕ New Recurring Rule", "callback_data", "PL_MON_REC_NEW")));
                if (rules.isEmpty()) {
                    rows.add(List.of(Map.of("text", "🔙 Money", "callback_data", "PL_MONEY")));
                    apiClient.sendMessage(botToken, chatId, "No recurring rules configured.", null, Map.of("inline_keyboard", rows));
                    return true;
                }
                StringBuilder sb = new StringBuilder("🔁 *Recurring Rules*\n\n");
                for (PlannerRecurringRule r : rules.stream().limit(8).toList()) {
                    sb.append("• *").append(r.getTitle()).append("* (").append(r.getType()).append(" • ").append(r.getFrequency())
                            .append(") ₹").append(r.getAmount()).append(" • Next: ").append(r.getNextRunDate())
                            .append(r.isPaused() ? " [PAUSED]" : "").append("\n");
                    rows.add(List.of(
                            Map.of("text", (r.isPaused() ? "▶ Resume" : "⏸ Pause") + " " + truncate(r.getTitle(), 10), "callback_data", "PL_MON_REC_PAUSE|" + r.getId() + "|" + (!r.isPaused())),
                            Map.of("text", "⏭ Skip", "callback_data", "PL_MON_REC_SKIP|" + r.getId()),
                            Map.of("text", "🗑", "callback_data", "PL_MON_REC_DEL|" + r.getId())
                    ));
                }
                rows.add(List.of(Map.of("text", "🔙 Money", "callback_data", "PL_MONEY")));
                apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", Map.of("inline_keyboard", rows));
                return true;
            }
            if ("PL_MON_REC_NEW".equals(data)) {
                sessionManager.setConversationState(chatId, "PL_AWAITING_REC_INPUT");
                apiClient.sendMessage(botToken, chatId, "🔁 Send `<EXPENSE|INCOME> | <Title> | <Amount> | <DAILY|WEEKLY|MONTHLY|YEARLY> [@Account]`, e.g.:\n`EXPENSE | Office Rent | 15000 | MONTHLY @HDFC`", "Markdown", null);
                return true;
            }
            if (data.startsWith("PL_MON_REC_PAUSE|")) {
                String[] p = data.split("\\|");
                Long id = Long.parseLong(p[1]);
                boolean pause = Boolean.parseBoolean(p[2]);
                PlannerRecurringRule upd = withFirm(firmId, () -> moneyService.setRecurringPaused(id, pause));
                apiClient.sendMessage(botToken, chatId, (upd.isPaused() ? "⏸ Paused: *" : "▶ Resumed: *") + upd.getTitle() + "*", "Markdown", null);
                return true;
            }
            if (data.startsWith("PL_MON_REC_SKIP|")) {
                Long id = Long.parseLong(data.split("\\|")[1]);
                PlannerRecurringRule upd = withFirm(firmId, () -> moneyService.skipNextOccurrence(id));
                apiClient.sendMessage(botToken, chatId, "⏭ Skipped next run of *" + upd.getTitle() + "*. Next: " + upd.getNextRunDate(), "Markdown", null);
                return true;
            }
            if (data.startsWith("PL_MON_REC_DEL|")) {
                Long id = Long.parseLong(data.split("\\|")[1]);
                boolean del = withFirm(firmId, () -> moneyService.deleteRecurringRule(id));
                apiClient.sendMessage(botToken, chatId, del ? "🗑 Recurring rule deleted." : "Recurring rule not found.", null, null);
                return true;
            }
            if (data.startsWith("PL_NL_CONFIRM|")) {
                String token = data.split("\\|", 2)[1];
                TelegramPlannerNlpParser.ParsedCommand cmd = pendingNlCommands.remove(token);
                if (cmd == null) {
                    apiClient.sendMessage(botToken, chatId, "⚠️ Confirmation expired. Please send the command again.", null, null);
                    return true;
                }
                executeParsedCommand(chatId, firmId, cmd, botToken);
                return true;
            }
            if (data.startsWith("PL_NL_CANCEL|")) {
                String token = data.split("\\|", 2)[1];
                pendingNlCommands.remove(token);
                apiClient.sendMessage(botToken, chatId, "❌ Action cancelled.", null, null);
                return true;
            }
        }

        // ── GOALS & HABITS ──
        if ("PL_GOALS".equals(data) || "PL_GOAL_LIST".equals(data) || "PL_GOAL_NEW".equals(data)
                || data.startsWith("PL_HABIT_CI|") || data.startsWith("PL_GOAL_INC|")
                || data.startsWith("PL_QUIT_RST|") || data.startsWith("PL_GOAL_PAUSE|")
                || data.startsWith("PL_GOAL_ARCH|")) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;
        }
        if ("PL_GOAL_NEW".equals(data)) {
            sessionManager.setConversationState(chatId, "PL_AWAITING_GOAL_INPUT");
            apiClient.sendMessage(botToken, chatId, "🎯 Send `<HABIT|GOAL|QUIT_HABIT> | <Title> [| <TargetValue> | <Unit>]`, e.g.:\n`HABIT | Morning Walk`\n`GOAL | Read Books | 12 | books`", "Markdown", null);
            return true;
        }
        if ("PL_GOALS".equals(data) || "PL_GOAL_LIST".equals(data)) {
            List<Goal> list = withFirm(firmId, () -> goalService.getGoalsByFirm(firmId))
                    .stream().filter(g -> !g.isArchived()).limit(8).toList();
            List<List<Map<String, Object>>> rows = new ArrayList<>();
            rows.add(List.of(Map.of("text", "➕ New Goal / Habit", "callback_data", "PL_GOAL_NEW")));
            if (list.isEmpty()) {
                rows.add(List.of(Map.of("text", "🔙 Planner", "callback_data", "PL_MENU")));
                apiClient.sendMessage(botToken, chatId, "No active goals or habits.", null, Map.of("inline_keyboard", rows));
                return true;
            }
            StringBuilder sb = new StringBuilder("🎯 *Goals & Habits*\n\n");
            for (Goal g : list) {
                boolean isPaused = "PAUSED".equalsIgnoreCase(g.getStatus());
                sb.append("• *").append(g.getTitle()).append("* [`").append(g.getGoalType()).append("`]");
                if (isPaused) sb.append(" [PAUSED]");
                List<Map<String, Object>> row = new ArrayList<>();
                if (g.getGoalType() == GoalType.HABIT) {
                    sb.append(" • Streak: ").append(g.getCurrentStreak()).append("d");
                    row.add(Map.of("text", "✓ Check-in: " + truncate(g.getTitle(), 14), "callback_data", "PL_HABIT_CI|" + g.getId()));
                } else if (g.getGoalType() == GoalType.QUIT_HABIT) {
                    sb.append(" • Clean: ").append(g.getCurrentStreak()).append("d");
                    row.add(Map.of("text", "↺ Reset: " + truncate(g.getTitle(), 14), "callback_data", "PL_QUIT_RST|" + g.getId()));
                } else {
                    sb.append(" • ").append(g.getCurrentValue()).append("/").append(g.getTargetValue()).append(" ").append(g.getUnit() != null ? g.getUnit() : "");
                    row.add(Map.of("text", "+1: " + truncate(g.getTitle(), 14), "callback_data", "PL_GOAL_INC|" + g.getId()));
                }
                row.add(Map.of("text", isPaused ? "▶" : "⏸", "callback_data", "PL_GOAL_PAUSE|" + g.getId() + "|" + (!isPaused)));
                row.add(Map.of("text", "📦", "callback_data", "PL_GOAL_ARCH|" + g.getId()));
                rows.add(row);
                sb.append("\n");
            }
            rows.add(List.of(Map.of("text", "🔙 Planner", "callback_data", "PL_MENU")));
            apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", Map.of("inline_keyboard", rows));
            return true;
        }
        if (data.startsWith("PL_HABIT_CI|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Goal g = withFirm(firmId, () -> goalService.checkInHabit(id));
            apiClient.sendMessage(botToken, chatId, "🔥 Checked in *" + g.getTitle() + "*! Streak: *" + g.getCurrentStreak() + "d*", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_GOAL_INC|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Goal g = withFirm(firmId, () -> goalService.incrementProgress(id, BigDecimal.ONE, LocalDate.now(), "Telegram +1"));
            apiClient.sendMessage(botToken, chatId, "📈 *" + g.getTitle() + "* updated: *" + g.getCurrentValue() + "/" + g.getTargetValue() + "*", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_QUIT_RST|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Goal g = withFirm(firmId, () -> goalService.resetQuitHabit(id, LocalDate.now(), "Telegram reset"));
            apiClient.sendMessage(botToken, chatId, "↺ Reset *" + g.getTitle() + "* start date to today.", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_GOAL_PAUSE|")) {
            String[] p = data.split("\\|");
            Long id = Long.parseLong(p[1]);
            boolean pause = Boolean.parseBoolean(p[2]);
            Goal g = withFirm(firmId, () -> goalService.setPaused(id, pause));
            apiClient.sendMessage(botToken, chatId, (pause ? "⏸ Paused: *" : "▶ Resumed: *") + g.getTitle() + "*", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_GOAL_ARCH|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Goal g = withFirm(firmId, () -> goalService.setArchived(id, true));
            apiClient.sendMessage(botToken, chatId, "📦 Archived: *" + g.getTitle() + "*", "Markdown", null);
            return true;
        }

        // ── NOTES ──
        if ("PL_NOTES".equals(data) || "PL_NOTE_NEW".equals(data) || "PL_NOTE_SEARCH".equals(data)
                || "PL_NOTE_LIST".equals(data) || data.startsWith("PL_NOTE_VIEW|")
                || data.startsWith("PL_NOTE_EDIT|") || data.startsWith("PL_NOTE_DEL|")) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;
        }
        if ("PL_NOTES".equals(data)) {
            Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                    List.of(Map.of("text", "➕ New Note", "callback_data", "PL_NOTE_NEW"),
                            Map.of("text", "🔍 Search Notes", "callback_data", "PL_NOTE_SEARCH")),
                    List.of(Map.of("text", "📄 Recent Notes", "callback_data", "PL_NOTE_LIST"),
                            Map.of("text", "🔙 Planner", "callback_data", "PL_MENU"))
            ));
            apiClient.sendMessage(botToken, chatId, "📝 *Notes*", "Markdown", kb);
            return true;
        }
        if ("PL_NOTE_NEW".equals(data)) {
            sessionManager.setConversationState(chatId, "PL_AWAITING_NOTE_INPUT");
            apiClient.sendMessage(botToken, chatId, "📝 Send `<Title> | <Content>`, e.g.:\n`Deployment SOP | Run mvnw test before tag`", "Markdown", null);
            return true;
        }
        if ("PL_NOTE_SEARCH".equals(data)) {
            sessionManager.setConversationState(chatId, "PL_AWAITING_NOTE_SEARCH");
            apiClient.sendMessage(botToken, chatId, "🔍 Send keyword to search notes:", null, null);
            return true;
        }
        if ("PL_NOTE_LIST".equals(data)) {
            List<Note> list = withFirm(firmId, () -> noteService.getByFirm(firmId)).stream().limit(8).toList();
            sendNoteList(chatId, list, botToken);
            return true;
        }
        if (data.startsWith("PL_NOTE_VIEW|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            Note n = withFirm(firmId, () -> noteService.getByFirm(firmId)).stream()
                    .filter(x -> id.equals(x.getId())).findFirst().orElse(null);
            if (n == null) {
                apiClient.sendMessage(botToken, chatId, "Note not found.", null, null);
            } else {
                Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                        List.of(Map.of("text", "✏️ Edit Note", "callback_data", "PL_NOTE_EDIT|" + n.getId()),
                                Map.of("text", "🗑 Delete Note", "callback_data", "PL_NOTE_DEL|" + n.getId())),
                        List.of(Map.of("text", "🔙 Notes", "callback_data", "PL_NOTES"))
                ));
                apiClient.sendMessage(botToken, chatId, "📝 *" + n.getTitle() + "*\n\n" + (n.getContent() != null ? n.getContent() : ""), "Markdown", kb);
            }
            return true;
        }
        if (data.startsWith("PL_NOTE_EDIT|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            sessionManager.setActiveDraftId(chatId, id);
            sessionManager.setConversationState(chatId, "PL_AWAITING_NOTE_EDIT");
            apiClient.sendMessage(botToken, chatId, "✏️ Send updated `<Title> | <Content>` for this note:", "Markdown", null);
            return true;
        }
        if (data.startsWith("PL_NOTE_DEL|")) {
            Long id = Long.parseLong(data.split("\\|")[1]);
            boolean del = withFirm(firmId, () -> noteService.delete(id));
            apiClient.sendMessage(botToken, chatId, del ? "🗑 Note deleted." : "Note not found.", null, null);
            return true;
        }

        return false;
    }

    public boolean handleStateInput(Long chatId, Long userId, Long firmId, String state, String text, String botToken) throws Exception {
        if (state == null || !state.startsWith("PL_AWAITING_")) {
            return false;
        }
        if (!requireFirmAuth(chatId, userId, firmId, botToken)) {
            sessionManager.clearSessionState(chatId);
            return true;
        }
        try {
            if ("PL_AWAITING_TASK_INPUT".equals(state) || "PL_AWAITING_REM_INPUT".equals(state)) {
                boolean isRem = "PL_AWAITING_REM_INPUT".equals(state);
                String[] parts = text.split("\\|");
                String title = parts[0].trim();
                if (title.isEmpty()) throw new IllegalArgumentException("Title cannot be empty.");
                LocalDate due = parts.length > 1 && !parts[1].isBlank() ? LocalDate.parse(parts[1].trim()) : (isRem ? LocalDate.now().plusDays(1) : null);
                String prio = parts.length > 2 && !parts[2].isBlank() ? parts[2].trim().toUpperCase() : "MEDIUM";
                Reminder saved = withFirm(firmId, () -> reminderService.create(Reminder.builder()
                        .firmId(firmId).title(title).type(isRem ? "reminder" : "task").status("TO_DO").priority(prio)
                        .dueDate(due != null ? due.atTime(isRem ? 9 : 12, 0) : null).build()));
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, (isRem ? "⏰ Reminder created: *" : "✅ Task created: *") + saved.getTitle() + "* (`" + saved.getPriority() + "`)", "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_ACCT_INPUT".equals(state)) {
                String[] parts = text.split("\\|");
                if (parts.length < 2) throw new IllegalArgumentException("Use format: `Name | BANK | 25000`");
                String name = parts[0].trim();
                String acctType = parts[1].trim().toUpperCase();
                BigDecimal opening = parts.length > 2 && !parts[2].isBlank() ? new BigDecimal(parts[2].trim()) : BigDecimal.ZERO;
                PlannerAccount saved = withFirm(firmId, () -> moneyService.createAccount(PlannerAccount.builder()
                        .firmId(firmId).name(name).accountType(acctType).openingBalance(opening).build()));
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "🏦 Account created: *" + saved.getName() + "* (`" + saved.getAccountType() + "`) ₹" + saved.getCalculatedBalance(), "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_REC_INPUT".equals(state)) {
                String[] parts = text.split("\\|");
                if (parts.length < 4) throw new IllegalArgumentException("Use format: `EXPENSE | Rent | 15000 | MONTHLY [@Account]`");
                String type = parts[0].trim().toUpperCase();
                String title = parts[1].trim();
                BigDecimal amt = new BigDecimal(parts[2].trim());
                String freqPart = parts[3].trim();
                String acctHint = null;
                int atIdx = freqPart.indexOf('@');
                if (atIdx >= 0) {
                    acctHint = freqPart.substring(atIdx + 1).trim();
                    freqPart = freqPart.substring(0, atIdx).trim();
                }
                String freq = freqPart.toUpperCase();
                String finalHint = acctHint;
                PlannerRecurringRule saved = withFirm(firmId, () -> {
                    PlannerAccount target = resolveAccount(firmId, finalHint);
                    return moneyService.createRecurringRule(PlannerRecurringRule.builder()
                            .firmId(firmId).type(type).title(title).amount(amt).category(title)
                            .frequency(freq).startDate(LocalDate.now()).nextRunDate(LocalDate.now())
                            .accountId(target.getId()).build());
                });
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "🔁 Recurring rule created: *" + saved.getTitle() + "* (`" + saved.getFrequency() + "`) ₹" + saved.getAmount(), "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_GOAL_INPUT".equals(state)) {
                String[] parts = text.split("\\|");
                if (parts.length < 2) throw new IllegalArgumentException("Use format: `HABIT | Morning Walk` or `GOAL | Read Books | 12 | books`");
                GoalType gType = GoalType.valueOf(parts[0].trim().toUpperCase());
                String title = parts[1].trim();
                BigDecimal targetVal = parts.length > 2 && !parts[2].isBlank() ? new BigDecimal(parts[2].trim()) : BigDecimal.ONE;
                String unit = parts.length > 3 && !parts[3].isBlank() ? parts[3].trim() : null;
                Goal saved = withFirm(firmId, () -> goalService.createGoal(Goal.builder()
                        .firmId(firmId).goalType(gType).title(title).targetValue(targetVal)
                        .currentValue(BigDecimal.ZERO).unit(unit).startDate(LocalDate.now()).status("ACTIVE").build()));
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "🎯 Created *" + saved.getTitle() + "* (`" + saved.getGoalType() + "`)", "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_INCOME".equals(state)) {
                String[] tokens = text.trim().split("\\s+", 2);
                BigDecimal amt = new BigDecimal(tokens[0]);
                String desc = tokens.length > 1 ? tokens[1].trim() : "Income";
                String acctHint = null;
                int atIdx = desc.indexOf('@');
                if (atIdx >= 0) {
                    acctHint = desc.substring(atIdx + 1).trim();
                    desc = desc.substring(0, atIdx).trim();
                }
                final String finalDesc = desc.isEmpty() ? "Income" : desc;
                final String finalHint = acctHint;
                PlannerTransaction saved = withFirm(firmId, () -> {
                    PlannerAccount target = resolveAccount(firmId, finalHint);
                    return moneyService.createTransaction(PlannerTransaction.builder()
                            .firmId(firmId).type("INCOME").title(finalDesc).amount(amt)
                            .category("Income").transactionDate(LocalDate.now()).accountId(target.getId()).build());
                });
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "✅ Income recorded: *₹" + saved.getAmount() + "* — " + saved.getTitle(), "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_TRANSFER".equals(state)) {
                String[] arrow = text.split("->");
                if (arrow.length != 2) throw new IllegalArgumentException("Use format: `5000 HDFC -> Cash`");
                String[] left = arrow[0].trim().split("\\s+", 2);
                if (left.length < 2) throw new IllegalArgumentException("Use format: `5000 HDFC -> Cash`");
                BigDecimal amt = new BigDecimal(left[0]);
                String fromName = left[1].trim();
                String toName = arrow[1].trim();
                PlannerTransaction saved = withFirm(firmId, () -> {
                    PlannerAccount from = resolveAccount(firmId, fromName);
                    PlannerAccount to = resolveAccount(firmId, toName);
                    return moneyService.createTransaction(PlannerTransaction.builder()
                            .firmId(firmId).type("TRANSFER").title("Transfer: " + from.getName() + " → " + to.getName())
                            .amount(amt).transactionDate(LocalDate.now())
                            .accountId(from.getId()).transferAccountId(to.getId()).build());
                });
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "⇄ Transfer completed: *₹" + saved.getAmount() + "*", "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_NOTE_INPUT".equals(state)) {
                String[] parts = text.split("\\|", 2);
                String title = parts[0].trim();
                String content = parts.length > 1 ? parts[1].trim() : "";
                Note saved = withFirm(firmId, () -> noteService.create(Note.builder().firmId(firmId).title(title).content(content).build()));
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "✅ Note saved: *" + saved.getTitle() + "*", "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_NOTE_EDIT".equals(state)) {
                Long noteId = sessionManager.getSession(chatId).map(s -> s.getActiveDraftId()).orElse(null);
                if (noteId == null) throw new IllegalStateException("No note selected for editing.");
                String[] parts = text.split("\\|", 2);
                String title = parts[0].trim();
                if (title.isEmpty()) throw new IllegalArgumentException("Title cannot be empty.");
                String content = parts.length > 1 ? parts[1].trim() : "";
                Note updated = withFirm(firmId, () -> noteService.update(noteId, Note.builder().title(title).content(content).build()));
                sessionManager.clearSessionState(chatId);
                apiClient.sendMessage(botToken, chatId, "✅ Note updated: *" + updated.getTitle() + "*", "Markdown", null);
                return true;
            }
            if ("PL_AWAITING_NOTE_SEARCH".equals(state)) {
                String q = text.trim().toLowerCase();
                List<Note> hits = withFirm(firmId, () -> noteService.getByFirm(firmId)).stream()
                        .filter(n -> (n.getTitle() != null && n.getTitle().toLowerCase().contains(q)) || (n.getContent() != null && n.getContent().toLowerCase().contains(q)))
                        .limit(8).toList();
                sessionManager.clearSessionState(chatId);
                sendNoteList(chatId, hits, botToken);
                return true;
            }
        } catch (Exception ex) {
            apiClient.sendMessage(botToken, chatId, "⚠️ Invalid input: " + ex.getMessage() + "\nPlease try again or send `/cancel`.", "Markdown", null);
            return true;
        }
        return false;
    }

    public boolean tryHandleNaturalLanguage(Long chatId, Long userId, Long firmId, String text, String botToken) throws Exception {
        TelegramPlannerNlpParser.ParsedCommand cmd = nlpParser.parse(text);
        if (cmd == null) return false;
        if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;

        if (cmd.needsConfirmation) {
            String token = UUID.randomUUID().toString().substring(0, 8);
            pendingNlCommands.put(token, cmd);
            String summary = switch (cmd.intent) {
                case EXPENSE -> "💸 Record Expense: *₹" + cmd.amount + "* for *" + cmd.category + "*" + (cmd.accountHint != null ? " from `" + cmd.accountHint + "`" : "");
                case INCOME -> "➕ Record Income: *₹" + cmd.amount + "* (" + cmd.title + ")" + (cmd.accountHint != null ? " into `" + cmd.accountHint + "`" : "");
                case TRANSFER -> "⇄ Transfer: *₹" + cmd.amount + "* from `" + cmd.accountHint + "` → `" + cmd.toAccountHint + "`";
                default -> cmd.title;
            };
            Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                    List.of(Map.of("text", "✅ Confirm", "callback_data", "PL_NL_CONFIRM|" + token),
                            Map.of("text", "❌ Cancel", "callback_data", "PL_NL_CANCEL|" + token))
            ));
            apiClient.sendMessage(botToken, chatId, "🤖 *Confirm Action*\n\n" + summary, "Markdown", kb);
            return true;
        }

        return executeParsedCommand(chatId, firmId, cmd, botToken);
    }

    private boolean executeParsedCommand(Long chatId, Long firmId, TelegramPlannerNlpParser.ParsedCommand cmd, String botToken) throws Exception {
        try {
            switch (cmd.intent) {
                case BALANCE_QUERY -> {
                    List<PlannerAccount> accts = withFirm(firmId, () -> moneyService.listAccounts(firmId, false));
                    if (cmd.accountHint != null && !cmd.accountHint.isBlank()) {
                        String q = cmd.accountHint.toLowerCase(Locale.ROOT);
                        PlannerAccount match = accts.stream().filter(a -> a.getName().toLowerCase(Locale.ROOT).contains(q)).findFirst().orElse(null);
                        if (match == null) {
                            apiClient.sendMessage(botToken, chatId, "⚠️ No active Money account matching `" + cmd.accountHint + "`.", "Markdown", null);
                        } else {
                            apiClient.sendMessage(botToken, chatId, "🏦 *" + match.getName() + "* balance: *₹" + (match.getCalculatedBalance() != null ? match.getCalculatedBalance() : BigDecimal.ZERO) + "*", "Markdown", null);
                        }
                    } else {
                        sendAccountBalances(chatId, firmId, botToken);
                    }
                    return true;
                }
                case MONTHLY_SUMMARY -> {
                    sendMonthlySummary(chatId, firmId, botToken);
                    return true;
                }
                case LIST_TASKS -> {
                    List<Reminder> items = withFirm(firmId, () -> reminderService.getActiveByFirm(firmId)).stream()
                            .filter(r -> !r.isArchived() && !"DONE".equalsIgnoreCase(r.getStatus())).limit(10).toList();
                    if (items.isEmpty()) {
                        apiClient.sendMessage(botToken, chatId, "📋 No pending tasks.", null, null);
                    } else {
                        StringBuilder sb = new StringBuilder("📋 *Pending Tasks*\n\n");
                        for (Reminder r : items) {
                            sb.append("• *").append(r.getTitle()).append("* [`").append(r.getStatus() != null ? r.getStatus() : "TO_DO").append("`]\n");
                        }
                        apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", null);
                    }
                    return true;
                }
                case CREATE_TASK -> {
                    Reminder saved = withFirm(firmId, () -> reminderService.create(Reminder.builder()
                            .firmId(firmId).title(cmd.title).type("task").status("TO_DO").priority("MEDIUM")
                            .dueDate(cmd.dueDate != null ? cmd.dueDate.atTime(12, 0) : null).build()));
                    apiClient.sendMessage(botToken, chatId, "✅ Task created: *" + saved.getTitle() + "*" + (cmd.dueDate != null ? " (Due " + cmd.dueDate + ")" : ""), "Markdown", null);
                    return true;
                }
                case COMPLETE_TASK -> {
                    String q = cmd.title.toLowerCase(Locale.ROOT);
                    List<Reminder> active = withFirm(firmId, () -> reminderService.getActiveByFirm(firmId)).stream()
                            .filter(r -> !r.isArchived() && !"DONE".equalsIgnoreCase(r.getStatus()))
                            .filter(r -> r.getTitle() != null && r.getTitle().toLowerCase(Locale.ROOT).contains(q))
                            .toList();
                    if (active.isEmpty()) {
                        apiClient.sendMessage(botToken, chatId, "⚠️ No pending task matching *" + cmd.title + "*.", "Markdown", null);
                    } else {
                        Reminder done = withFirm(firmId, () -> reminderService.markDone(active.get(0).getId()));
                        apiClient.sendMessage(botToken, chatId, "✅ Marked done: *" + done.getTitle() + "*", "Markdown", null);
                    }
                    return true;
                }
                case MOVE_TASK -> {
                    String q = cmd.title.toLowerCase(Locale.ROOT);
                    List<Reminder> active = withFirm(firmId, () -> reminderService.getActiveByFirm(firmId)).stream()
                            .filter(r -> !r.isArchived())
                            .filter(r -> r.getTitle() != null && r.getTitle().toLowerCase(Locale.ROOT).contains(q))
                            .toList();
                    if (active.isEmpty()) {
                        apiClient.sendMessage(botToken, chatId, "⚠️ No active task matching *" + cmd.title + "*.", "Markdown", null);
                    } else {
                        Reminder moved = withFirm(firmId, () -> reminderService.moveTask(active.get(0).getId(), cmd.category, null));
                        apiClient.sendMessage(botToken, chatId, "✅ Moved *" + moved.getTitle() + "* → `" + moved.getStatus() + "`", "Markdown", null);
                    }
                    return true;
                }
                case CREATE_NOTE -> {
                    Note saved = withFirm(firmId, () -> noteService.create(Note.builder().firmId(firmId).title(truncate(cmd.title, 48)).content(cmd.title).build()));
                    apiClient.sendMessage(botToken, chatId, "📝 Note saved: *" + saved.getTitle() + "*", "Markdown", null);
                    return true;
                }
                case HABIT_CHECKIN -> {
                    String q = cmd.title.toLowerCase(Locale.ROOT);
                    Goal match = withFirm(firmId, () -> goalService.getGoalsByFirm(firmId)).stream()
                            .filter(g -> !g.isArchived() && g.getGoalType() == GoalType.HABIT)
                            .filter(g -> g.getTitle() != null && g.getTitle().toLowerCase(Locale.ROOT).contains(q))
                            .findFirst().orElse(null);
                    if (match == null) {
                        apiClient.sendMessage(botToken, chatId, "⚠️ No active habit matching *" + cmd.title + "*.", "Markdown", null);
                    } else {
                        Goal checked = withFirm(firmId, () -> goalService.checkInHabit(match.getId()));
                        apiClient.sendMessage(botToken, chatId, "🔥 Checked in *" + checked.getTitle() + "*! Streak: *" + checked.getCurrentStreak() + "d*", "Markdown", null);
                    }
                    return true;
                }
                case EXPENSE -> {
                    PlannerTransaction saved = withFirm(firmId, () -> {
                        PlannerAccount acct = resolveAccount(firmId, cmd.accountHint);
                        return moneyService.createTransaction(PlannerTransaction.builder()
                                .firmId(firmId).type("EXPENSE").title(cmd.title).category(cmd.category)
                                .amount(cmd.amount).transactionDate(LocalDate.now()).accountId(acct.getId()).build());
                    });
                    apiClient.sendMessage(botToken, chatId, "💸 Expense recorded: *₹" + saved.getAmount() + "* — " + saved.getTitle(), "Markdown", null);
                    return true;
                }
                case INCOME -> {
                    PlannerTransaction saved = withFirm(firmId, () -> {
                        PlannerAccount acct = resolveAccount(firmId, cmd.accountHint);
                        return moneyService.createTransaction(PlannerTransaction.builder()
                                .firmId(firmId).type("INCOME").title(cmd.title).category("Income")
                                .amount(cmd.amount).transactionDate(LocalDate.now()).accountId(acct.getId()).build());
                    });
                    apiClient.sendMessage(botToken, chatId, "➕ Income recorded: *₹" + saved.getAmount() + "* — " + saved.getTitle(), "Markdown", null);
                    return true;
                }
                case TRANSFER -> {
                    PlannerTransaction saved = withFirm(firmId, () -> {
                        PlannerAccount from = resolveAccount(firmId, cmd.accountHint);
                        PlannerAccount to = resolveAccount(firmId, cmd.toAccountHint);
                        return moneyService.createTransaction(PlannerTransaction.builder()
                                .firmId(firmId).type("TRANSFER").title("Transfer: " + from.getName() + " → " + to.getName())
                                .amount(cmd.amount).transactionDate(LocalDate.now())
                                .accountId(from.getId()).transferAccountId(to.getId()).build());
                    });
                    apiClient.sendMessage(botToken, chatId, "⇄ Transfer completed: *₹" + saved.getAmount() + "*", "Markdown", null);
                    return true;
                }
            }
        } catch (Exception ex) {
            apiClient.sendMessage(botToken, chatId, "⚠️ Could not complete action: " + ex.getMessage(), null, null);
            return true;
        }
        return false;
    }

    private PlannerAccount resolveAccount(Long firmId, String hint) {
        List<PlannerAccount> accts = moneyService.listAccounts(firmId, false);
        if (accts.isEmpty()) throw new IllegalStateException("No active Money account found.");
        if (hint == null || hint.isBlank()) return accts.get(0);
        String q = hint.toLowerCase(Locale.ROOT);
        return accts.stream().filter(a -> a.getName().toLowerCase(Locale.ROOT).contains(q)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Account not found: " + hint));
    }

    private void sendAccountBalances(Long chatId, Long firmId, String botToken) throws Exception {
        List<PlannerAccount> accts = withFirm(firmId, () -> moneyService.listAccounts(firmId, false));
        if (accts.isEmpty()) {
            apiClient.sendMessage(botToken, chatId, "No Money accounts yet. Tap ➕ New Account or create one in RupeeCRM.", null, null);
            return;
        }
        StringBuilder sb = new StringBuilder("🏦 *Account Balances*\n\n");
        BigDecimal total = BigDecimal.ZERO;
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        for (PlannerAccount a : accts) {
            BigDecimal bal = a.getCalculatedBalance() != null ? a.getCalculatedBalance() : BigDecimal.ZERO;
            total = total.add(bal);
            sb.append("• *").append(a.getName()).append("* (`").append(a.getAccountType()).append("`): ₹").append(bal).append("\n");
            rows.add(List.of(Map.of("text", "📦 Archive " + truncate(a.getName(), 18), "callback_data", "PL_MON_ACCT_ARCH|" + a.getId())));
        }
        sb.append("\n*Total:* ₹").append(total);
        rows.add(List.of(Map.of("text", "🔙 Money", "callback_data", "PL_MONEY")));
        apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", Map.of("inline_keyboard", rows));
    }

    private void sendMonthlySummary(Long chatId, Long firmId, String botToken) throws Exception {
        LocalDate now = LocalDate.now();
        Map<String, Object> summary = withFirm(firmId, () -> moneyService.getMoneySummary(firmId, now.withDayOfMonth(1), now));
        StringBuilder sb = new StringBuilder("📊 *Monthly Money Summary* (" + summary.get("from") + " to " + summary.get("to") + ")\n\n");
        sb.append("• *Total Balance:* ₹").append(summary.get("totalBalance")).append("\n");
        sb.append("• *Money In:* ₹").append(summary.get("moneyIn")).append("\n");
        sb.append("• *Money Out:* ₹").append(summary.get("moneyOut")).append("\n");
        sb.append("• *Net Cashflow:* ₹").append(summary.get("netCashflow")).append("\n");
        sb.append("• *Transactions:* ").append(summary.get("transactionCount")).append("\n");
        Object catObj = summary.get("expenseByCategory");
        if (catObj instanceof Map<?, ?> cats && !cats.isEmpty()) {
            sb.append("\n*Expenses by Category:*\n");
            for (Map.Entry<?, ?> e : cats.entrySet()) {
                sb.append("  - ").append(e.getKey()).append(": ₹").append(e.getValue()).append("\n");
            }
        }
        apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", null);
    }

    private void sendNoteList(Long chatId, List<Note> list, String botToken) throws Exception {
        if (list.isEmpty()) {
            apiClient.sendMessage(botToken, chatId, "No matching notes found.", null, null);
            return;
        }
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        for (Note n : list) {
            rows.add(List.of(Map.of("text", "📄 " + truncate(n.getTitle(), 28), "callback_data", "PL_NOTE_VIEW|" + n.getId())));
        }
        rows.add(List.of(Map.of("text", "🔙 Notes", "callback_data", "PL_NOTES")));
        apiClient.sendMessage(botToken, chatId, "📝 *Notes* (tap to view):", "Markdown", Map.of("inline_keyboard", rows));
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
