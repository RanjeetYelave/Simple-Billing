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

@Service
public class TelegramPlannerHandler {

    private final TelegramApiClient apiClient;
    private final TelegramSecurityManager securityManager;
    private final TelegramSessionManager sessionManager;
    private final ReminderService reminderService;
    private final PlannerMoneyService moneyService;
    private final GoalService goalService;
    private final NoteService noteService;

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
        if ("PL_TASKS".equals(data) || "PL_TASK_NEW".equals(data) || "PL_TASK_LIST".equals(data)
                || "PL_REM_LIST".equals(data) || data.startsWith("PL_TASK_MOVE|")) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;
        }
        if ("PL_TASKS".equals(data)) {
            Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                    List.of(Map.of("text", "➕ Create Task", "callback_data", "PL_TASK_NEW"),
                            Map.of("text", "📋 Active Tasks", "callback_data", "PL_TASK_LIST")),
                    List.of(Map.of("text", "🔔 View Reminders", "callback_data", "PL_REM_LIST"),
                            Map.of("text", "🔙 Planner", "callback_data", "PL_MENU"))
            ));
            apiClient.sendMessage(botToken, chatId, "📋 *Tasks & Reminders*", "Markdown", kb);
            return true;
        }
        if ("PL_TASK_NEW".equals(data)) {
            sessionManager.setConversationState(chatId, "PL_AWAITING_TASK_INPUT");
            apiClient.sendMessage(botToken, chatId, "📝 Send task title (optional: `| YYYY-MM-DD | HIGH`), e.g.:\n`Complete API review | 2026-12-12 | HIGH`", "Markdown", null);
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
                rows.add(List.of(Map.of("text", "Move '" + truncate(r.getTitle(), 16) + "' → " + next, "callback_data", "PL_TASK_MOVE|" + r.getId() + "|" + next)));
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

        // ── MONEY (Explicit Firm Authorization Required) ──
        if (data.startsWith("PL_MON") || "PL_MONEY".equals(data) || "PL_EXP".equals(data) || "PL_SAV".equals(data)) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;

            if ("PL_MONEY".equals(data)) {
                Map<String, Object> kb = Map.of("inline_keyboard", List.of(
                        List.of(Map.of("text", "➕ Record Income", "callback_data", "PL_MON_INC"),
                                Map.of("text", "💸 Record Expense", "callback_data", "PL_EXP")),
                        List.of(Map.of("text", "⇄ Transfer", "callback_data", "PL_MON_TRF"),
                                Map.of("text", "🏦 Account Balances", "callback_data", "PL_MON_BAL")),
                        List.of(Map.of("text", "📜 Recent Txns", "callback_data", "PL_MON_TXN"),
                                Map.of("text", "🔁 Recurring", "callback_data", "PL_MON_REC")),
                        List.of(Map.of("text", "🔙 Planner", "callback_data", "PL_MENU"))
                ));
                apiClient.sendMessage(botToken, chatId, "💰 *Money Management*", "Markdown", kb);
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
                List<PlannerAccount> accts = withFirm(firmId, () -> moneyService.listAccounts(firmId, false));
                if (accts.isEmpty()) {
                    apiClient.sendMessage(botToken, chatId, "No Money accounts yet. Create one in RupeeCRM Planner → Money → Accounts.", null, null);
                    return true;
                }
                StringBuilder sb = new StringBuilder("🏦 *Account Balances*\n\n");
                BigDecimal total = BigDecimal.ZERO;
                for (PlannerAccount a : accts) {
                    BigDecimal bal = a.getCalculatedBalance() != null ? a.getCalculatedBalance() : BigDecimal.ZERO;
                    total = total.add(bal);
                    sb.append("• *").append(a.getName()).append("* (`").append(a.getAccountType()).append("`): ₹").append(bal).append("\n");
                }
                sb.append("\n*Total:* ₹").append(total);
                apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", null);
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
                for (PlannerTransaction t : txns) {
                    sb.append("• ").append(t.getTransactionDate()).append(" `").append(t.getType()).append("` *")
                            .append(t.getTitle()).append("* — ₹").append(t.getAmount()).append("\n");
                }
                apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", null);
                return true;
            }
            if ("PL_MON_REC".equals(data)) {
                List<PlannerRecurringRule> rules = withFirm(firmId, () -> moneyService.listRecurringRules(firmId));
                if (rules.isEmpty()) {
                    apiClient.sendMessage(botToken, chatId, "No recurring rules configured.", null, null);
                    return true;
                }
                StringBuilder sb = new StringBuilder("🔁 *Recurring Rules*\n\n");
                for (PlannerRecurringRule r : rules) {
                    sb.append("• *").append(r.getTitle()).append("* (").append(r.getType()).append(" • ").append(r.getFrequency())
                            .append(") ₹").append(r.getAmount()).append(" • Next: ").append(r.getNextRunDate())
                            .append(r.isPaused() ? " [PAUSED]" : "").append("\n");
                }
                apiClient.sendMessage(botToken, chatId, sb.toString(), "Markdown", null);
                return true;
            }
        }

        // ── GOALS & HABITS ──
        if ("PL_GOALS".equals(data) || "PL_GOAL_LIST".equals(data) || data.startsWith("PL_HABIT_CI|")
                || data.startsWith("PL_GOAL_INC|") || data.startsWith("PL_QUIT_RST|")) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) return true;
        }
        if ("PL_GOALS".equals(data) || "PL_GOAL_LIST".equals(data)) {
            List<Goal> list = withFirm(firmId, () -> goalService.getGoalsByFirm(firmId))
                    .stream().filter(g -> !g.isArchived()).limit(8).toList();
            if (list.isEmpty()) {
                apiClient.sendMessage(botToken, chatId, "No active goals or habits.", null, null);
                return true;
            }
            List<List<Map<String, Object>>> rows = new ArrayList<>();
            StringBuilder sb = new StringBuilder("🎯 *Goals & Habits*\n\n");
            for (Goal g : list) {
                sb.append("• *").append(g.getTitle()).append("* [`").append(g.getGoalType()).append("`]");
                if (g.getGoalType() == GoalType.HABIT) {
                    sb.append(" • Streak: ").append(g.getCurrentStreak()).append("d");
                    rows.add(List.of(Map.of("text", "✓ Check-in: " + truncate(g.getTitle(), 20), "callback_data", "PL_HABIT_CI|" + g.getId())));
                } else if (g.getGoalType() == GoalType.QUIT_HABIT) {
                    sb.append(" • Clean: ").append(g.getCurrentStreak()).append("d");
                    rows.add(List.of(Map.of("text", "↺ Reset: " + truncate(g.getTitle(), 20), "callback_data", "PL_QUIT_RST|" + g.getId())));
                } else {
                    sb.append(" • ").append(g.getCurrentValue()).append("/").append(g.getTargetValue()).append(" ").append(g.getUnit() != null ? g.getUnit() : "");
                    rows.add(List.of(Map.of("text", "+1 Progress: " + truncate(g.getTitle(), 18), "callback_data", "PL_GOAL_INC|" + g.getId())));
                }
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

        // ── NOTES ──
        if ("PL_NOTES".equals(data) || "PL_NOTE_NEW".equals(data) || "PL_NOTE_SEARCH".equals(data)
                || "PL_NOTE_LIST".equals(data) || data.startsWith("PL_NOTE_VIEW|")) {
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
                apiClient.sendMessage(botToken, chatId, "📝 *" + n.getTitle() + "*\n\n" + (n.getContent() != null ? n.getContent() : ""), "Markdown", null);
            }
            return true;
        }

        return false;
    }

    public boolean handleStateInput(Long chatId, Long userId, Long firmId, String state, String text, String botToken) throws Exception {
        if ("PL_AWAITING_TASK_INPUT".equals(state)) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) {
                sessionManager.clearSessionState(chatId);
                return true;
            }
            String[] parts = text.split("\\|");
            String title = parts[0].trim();
            LocalDate due = parts.length > 1 && !parts[1].isBlank() ? LocalDate.parse(parts[1].trim()) : null;
            String prio = parts.length > 2 && !parts[2].isBlank() ? parts[2].trim().toUpperCase() : "MEDIUM";
            Reminder saved = withFirm(firmId, () -> reminderService.create(Reminder.builder()
                    .firmId(firmId).title(title).type("task").status("TO_DO").priority(prio)
                    .dueDate(due != null ? due.atTime(12, 0) : null).build()));
            sessionManager.clearSessionState(chatId);
            apiClient.sendMessage(botToken, chatId, "✅ Task created: *" + saved.getTitle() + "* (`" + saved.getPriority() + "`)", "Markdown", null);
            return true;
        }
        if ("PL_AWAITING_INCOME".equals(state)) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) {
                sessionManager.clearSessionState(chatId);
                return true;
            }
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
                List<PlannerAccount> accts = moneyService.listAccounts(firmId, false);
                if (accts.isEmpty()) throw new IllegalStateException("No active Money account found.");
                PlannerAccount target = finalHint != null
                        ? accts.stream().filter(a -> a.getName().toLowerCase().contains(finalHint.toLowerCase())).findFirst().orElse(null)
                        : accts.get(0);
                if (target == null) throw new IllegalArgumentException("Account not found: " + finalHint);
                return moneyService.createTransaction(PlannerTransaction.builder()
                        .firmId(firmId).type("INCOME").title(finalDesc).amount(amt)
                        .category("Income").transactionDate(LocalDate.now()).accountId(target.getId()).build());
            });
            sessionManager.clearSessionState(chatId);
            apiClient.sendMessage(botToken, chatId, "✅ Income recorded: *₹" + saved.getAmount() + "* — " + saved.getTitle(), "Markdown", null);
            return true;
        }
        if ("PL_AWAITING_TRANSFER".equals(state)) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) {
                sessionManager.clearSessionState(chatId);
                return true;
            }
            String[] arrow = text.split("->");
            if (arrow.length != 2) throw new IllegalArgumentException("Use format: `5000 HDFC -> Cash`");
            String[] left = arrow[0].trim().split("\\s+", 2);
            BigDecimal amt = new BigDecimal(left[0]);
            String fromName = left[1].trim();
            String toName = arrow[1].trim();
            PlannerTransaction saved = withFirm(firmId, () -> {
                List<PlannerAccount> accts = moneyService.listAccounts(firmId, false);
                PlannerAccount from = accts.stream().filter(a -> a.getName().toLowerCase().contains(fromName.toLowerCase())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Source account not found: " + fromName));
                PlannerAccount to = accts.stream().filter(a -> a.getName().toLowerCase().contains(toName.toLowerCase())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Destination account not found: " + toName));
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
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) {
                sessionManager.clearSessionState(chatId);
                return true;
            }
            String[] parts = text.split("\\|", 2);
            String title = parts[0].trim();
            String content = parts.length > 1 ? parts[1].trim() : "";
            Note saved = withFirm(firmId, () -> noteService.create(Note.builder().firmId(firmId).title(title).content(content).build()));
            sessionManager.clearSessionState(chatId);
            apiClient.sendMessage(botToken, chatId, "✅ Note saved: *" + saved.getTitle() + "*", "Markdown", null);
            return true;
        }
        if ("PL_AWAITING_NOTE_SEARCH".equals(state)) {
            if (!requireFirmAuth(chatId, userId, firmId, botToken)) {
                sessionManager.clearSessionState(chatId);
                return true;
            }
            String q = text.trim().toLowerCase();
            List<Note> hits = withFirm(firmId, () -> noteService.getByFirm(firmId)).stream()
                    .filter(n -> (n.getTitle() != null && n.getTitle().toLowerCase().contains(q)) || (n.getContent() != null && n.getContent().toLowerCase().contains(q)))
                    .limit(8).toList();
            sessionManager.clearSessionState(chatId);
            sendNoteList(chatId, hits, botToken);
            return true;
        }
        return false;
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
