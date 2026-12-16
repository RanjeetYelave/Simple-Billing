package com.billing.simple.billsoft.dto;

import com.billing.simple.billsoft.entities.*;
import com.billing.simple.billsoft.forecast.entity.ForecastProduct;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public class BackupDTO {
    private Map<String, Object> metadata;
    private FirmDetails firmDetails;
    private List<Customer> customers;
    private List<Product> products;
    private List<StockMovement> stockMovements;
    private List<Invoice> invoices;
    private List<Party> parties;
    private List<PartyPayment> partyPayments;
    private List<PurchaseOrder> purchaseOrders;
    private List<Reminder> reminders;
    private List<Note> notes;
    private List<PlannerAccount> plannerAccounts;
    private List<PlannerCategory> plannerCategories;
    private List<PlannerRecurringRule> plannerRecurringRules;
    private List<PlannerTransaction> plannerTransactions;
    private List<PlannerAccountValuation> plannerAccountValuations;
    private List<Goal> goals;
    private List<Employee> employees;
    private List<AttendanceRecord> attendanceRecords;
    private List<LeaveRecord> leaveRecords;
    private List<SalaryRecord> salaryRecords;
    private List<EmployeeAdvance> advances;
    private List<PromotionRecord> promotions;
    private List<BusinessLetter> businessLetters;
    private List<Notification> notifications;
    private List<NotificationPreference> notificationPreferences;
    private List<InvoicePayment> invoicePayments;
    private List<AppConfig> appConfigs;
    private List<EmployeeDocument> employeeDocuments;
    private List<FirmDetails> allFirms;
    private List<SalesReturn> salesReturns;
    private List<GoalLog> goalLogs;
    private List<PricingProfile> pricingProfiles;
    private List<CategoryPricingRule> categoryPricingRules;
    private List<SavedItem> savedItems;
    private List<ForecastProduct> forecastProducts;
    private List<InvoiceMigrationRecord> invoiceMigrationRecords;
    private List<BusinessPartyLink> businessPartyLinks;
    private List<BusinessIdentityAlias> businessIdentityAliases;
    private List<BusinessPartyLinkEvent> businessPartyLinkEvents;
    private List<ItemDuplicateDismissal> itemDuplicateDismissals;
    private List<ItemMergeAudit> itemMergeAudits;
    private List<CustomerPromiseToPay> customerPromises;
    private List<PromisePaymentAllocation> promisePaymentAllocations;
    private List<CustomerPromiseHistory> customerPromiseHistories;
    private List<com.billing.simple.billsoft.telegram.entities.TelegramAuthorizedUser> telegramAuthorizedUsers;
    private List<PurchaseOrderReceipt> purchaseOrderReceipts;
    private List<PurchaseOrderBatchRecord> purchaseOrderBatchRecords;

    public Long getSourceFirmId() {
        if (metadata != null && metadata.get("sourceFirmId") != null) {
            try {
                return Long.valueOf(metadata.get("sourceFirmId").toString());
            } catch (Exception ignored) {}
        }
        if (metadata != null && metadata.get("firmId") != null) {
            try {
                return Long.valueOf(metadata.get("firmId").toString());
            } catch (Exception ignored) {}
        }
        return firmDetails != null ? firmDetails.getId() : null;
    }

    public void setSourceFirmId(Long sourceFirmId) {
        if (metadata == null) {
            metadata = new java.util.HashMap<>();
        }
        metadata.put("sourceFirmId", sourceFirmId);
    }

    public List<PlannerAccount> getPlannerAccounts() {
        return plannerAccounts;
    }

    public void setPlannerAccounts(List<PlannerAccount> plannerAccounts) {
        this.plannerAccounts = plannerAccounts;
    }

    public List<PlannerCategory> getPlannerCategories() {
        return plannerCategories;
    }

    public void setPlannerCategories(List<PlannerCategory> plannerCategories) {
        this.plannerCategories = plannerCategories;
    }

    public List<PlannerRecurringRule> getPlannerRecurringRules() {
        return plannerRecurringRules;
    }

    public void setPlannerRecurringRules(List<PlannerRecurringRule> plannerRecurringRules) {
        this.plannerRecurringRules = plannerRecurringRules;
    }

    public List<PlannerTransaction> getPlannerTransactions() {
        return plannerTransactions;
    }

    public void setPlannerTransactions(List<PlannerTransaction> plannerTransactions) {
        this.plannerTransactions = plannerTransactions;
    }

    public List<PlannerAccountValuation> getPlannerAccountValuations() {
        return plannerAccountValuations;
    }

    public void setPlannerAccountValuations(List<PlannerAccountValuation> plannerAccountValuations) {
        this.plannerAccountValuations = plannerAccountValuations;
    }

    public List<Goal> getGoals() {
        return goals;
    }

    public void setGoals(List<Goal> goals) {
        this.goals = goals;
    }

    public List<GoalLog> getGoalLogs() {
        return goalLogs;
    }

    public void setGoalLogs(List<GoalLog> goalLogs) {
        this.goalLogs = goalLogs;
    }

    public List<SalesReturn> getSalesReturns() {
        return salesReturns;
    }

    public void setSalesReturns(List<SalesReturn> salesReturns) {
        this.salesReturns = salesReturns;
    }

    public List<AppConfig> getAppConfigs() {
        return appConfigs;
    }

    public void setAppConfigs(List<AppConfig> appConfigs) {
        this.appConfigs = appConfigs;
    }

    public List<EmployeeDocument> getEmployeeDocuments() {
        return employeeDocuments;
    }

    public void setEmployeeDocuments(List<EmployeeDocument> employeeDocuments) {
        this.employeeDocuments = employeeDocuments;
    }

    public List<FirmDetails> getAllFirms() {
        return allFirms;
    }

    public void setAllFirms(List<FirmDetails> allFirms) {
        this.allFirms = allFirms;
    }

    public List<InvoicePayment> getInvoicePayments() {
        return invoicePayments;
    }

    public void setInvoicePayments(List<InvoicePayment> invoicePayments) {
        this.invoicePayments = invoicePayments;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = metadata;
    }

    public FirmDetails getFirmDetails() {
        return firmDetails;
    }

    public void setFirmDetails(FirmDetails firmDetails) {
        this.firmDetails = firmDetails;
    }

    public List<Customer> getCustomers() {
        return customers;
    }

    public void setCustomers(List<Customer> customers) {
        this.customers = customers;
    }

    public List<Product> getProducts() {
        return products;
    }

    public void setProducts(List<Product> products) {
        this.products = products;
    }

    public List<StockMovement> getStockMovements() {
        return stockMovements;
    }

    public void setStockMovements(List<StockMovement> stockMovements) {
        this.stockMovements = stockMovements;
    }

    public List<Invoice> getInvoices() {
        return invoices;
    }

    public void setInvoices(List<Invoice> invoices) {
        this.invoices = invoices;
    }

    public List<Party> getParties() {
        return parties;
    }

    public void setParties(List<Party> parties) {
        this.parties = parties;
    }

    public List<PartyPayment> getPartyPayments() {
        return partyPayments;
    }

    public void setPartyPayments(List<PartyPayment> partyPayments) {
        this.partyPayments = partyPayments;
    }

    public List<PurchaseOrder> getPurchaseOrders() {
        return purchaseOrders;
    }

    public void setPurchaseOrders(List<PurchaseOrder> purchaseOrders) {
        this.purchaseOrders = purchaseOrders;
    }

    public List<Reminder> getReminders() {
        return reminders;
    }

    public void setReminders(List<Reminder> reminders) {
        this.reminders = reminders;
    }

    public List<Note> getNotes() {
        return notes;
    }

    public void setNotes(List<Note> notes) {
        this.notes = notes;
    }



    public List<Employee> getEmployees() {
        return employees;
    }

    public void setEmployees(List<Employee> employees) {
        this.employees = employees;
    }

    public List<AttendanceRecord> getAttendanceRecords() {
        return attendanceRecords;
    }

    public void setAttendanceRecords(List<AttendanceRecord> attendanceRecords) {
        this.attendanceRecords = attendanceRecords;
    }

    public List<LeaveRecord> getLeaveRecords() {
        return leaveRecords;
    }

    public void setLeaveRecords(List<LeaveRecord> leaveRecords) {
        this.leaveRecords = leaveRecords;
    }

    public List<SalaryRecord> getSalaryRecords() {
        return salaryRecords;
    }

    public void setSalaryRecords(List<SalaryRecord> salaryRecords) {
        this.salaryRecords = salaryRecords;
    }

    public List<EmployeeAdvance> getAdvances() {
        return advances;
    }

    public void setAdvances(List<EmployeeAdvance> advances) {
        this.advances = advances;
    }

    public List<PromotionRecord> getPromotions() {
        return promotions;
    }

    public void setPromotions(List<PromotionRecord> promotions) {
        this.promotions = promotions;
    }

    public List<BusinessLetter> getBusinessLetters() {
        return businessLetters;
    }

    public void setBusinessLetters(List<BusinessLetter> businessLetters) {
        this.businessLetters = businessLetters;
    }

    public List<Notification> getNotifications() {
        return notifications;
    }

    public void setNotifications(List<Notification> notifications) {
        this.notifications = notifications;
    }

    public List<NotificationPreference> getNotificationPreferences() {
        return notificationPreferences;
    }

    public void setNotificationPreferences(List<NotificationPreference> notificationPreferences) {
        this.notificationPreferences = notificationPreferences;
    }

    public List<PricingProfile> getPricingProfiles() {
        return pricingProfiles;
    }

    public void setPricingProfiles(List<PricingProfile> pricingProfiles) {
        this.pricingProfiles = pricingProfiles;
    }

    public List<CategoryPricingRule> getCategoryPricingRules() {
        return categoryPricingRules;
    }

    public void setCategoryPricingRules(List<CategoryPricingRule> categoryPricingRules) {
        this.categoryPricingRules = categoryPricingRules;
    }

    public List<SavedItem> getSavedItems() {
        return savedItems;
    }

    public void setSavedItems(List<SavedItem> savedItems) {
        this.savedItems = savedItems;
    }

    public List<ForecastProduct> getForecastProducts() {
        return forecastProducts;
    }

    public void setForecastProducts(List<ForecastProduct> forecastProducts) {
        this.forecastProducts = forecastProducts;
    }

    public List<InvoiceMigrationRecord> getInvoiceMigrationRecords() {
        return invoiceMigrationRecords;
    }

    public void setInvoiceMigrationRecords(List<InvoiceMigrationRecord> invoiceMigrationRecords) {
        this.invoiceMigrationRecords = invoiceMigrationRecords;
    }

    public List<BusinessPartyLink> getBusinessPartyLinks() {
        return businessPartyLinks;
    }

    public void setBusinessPartyLinks(List<BusinessPartyLink> businessPartyLinks) {
        this.businessPartyLinks = businessPartyLinks;
    }

    public List<BusinessIdentityAlias> getBusinessIdentityAliases() {
        return businessIdentityAliases;
    }

    public void setBusinessIdentityAliases(List<BusinessIdentityAlias> businessIdentityAliases) {
        this.businessIdentityAliases = businessIdentityAliases;
    }

    public List<BusinessPartyLinkEvent> getBusinessPartyLinkEvents() {
        return businessPartyLinkEvents;
    }

    public void setBusinessPartyLinkEvents(List<BusinessPartyLinkEvent> businessPartyLinkEvents) {
        this.businessPartyLinkEvents = businessPartyLinkEvents;
    }

    public List<ItemDuplicateDismissal> getItemDuplicateDismissals() {
        return itemDuplicateDismissals;
    }

    public void setItemDuplicateDismissals(List<ItemDuplicateDismissal> itemDuplicateDismissals) {
        this.itemDuplicateDismissals = itemDuplicateDismissals;
    }

    public List<ItemMergeAudit> getItemMergeAudits() {
        return itemMergeAudits;
    }

    public void setItemMergeAudits(List<ItemMergeAudit> itemMergeAudits) {
        this.itemMergeAudits = itemMergeAudits;
    }

    public List<CustomerPromiseToPay> getCustomerPromises() {
        return customerPromises;
    }

    public void setCustomerPromises(List<CustomerPromiseToPay> customerPromises) {
        this.customerPromises = customerPromises;
    }

    public List<PromisePaymentAllocation> getPromisePaymentAllocations() {
        return promisePaymentAllocations;
    }

    public void setPromisePaymentAllocations(List<PromisePaymentAllocation> promisePaymentAllocations) {
        this.promisePaymentAllocations = promisePaymentAllocations;
    }

    public List<CustomerPromiseHistory> getCustomerPromiseHistories() {
        return customerPromiseHistories;
    }

    public void setCustomerPromiseHistories(List<CustomerPromiseHistory> customerPromiseHistories) {
        this.customerPromiseHistories = customerPromiseHistories;
    }

    public List<com.billing.simple.billsoft.telegram.entities.TelegramAuthorizedUser> getTelegramAuthorizedUsers() {
        return telegramAuthorizedUsers;
    }

    public void setTelegramAuthorizedUsers(List<com.billing.simple.billsoft.telegram.entities.TelegramAuthorizedUser> telegramAuthorizedUsers) {
        this.telegramAuthorizedUsers = telegramAuthorizedUsers;
    }

    public List<PurchaseOrderReceipt> getPurchaseOrderReceipts() {
        return purchaseOrderReceipts;
    }

    public void setPurchaseOrderReceipts(List<PurchaseOrderReceipt> purchaseOrderReceipts) {
        this.purchaseOrderReceipts = purchaseOrderReceipts;
    }

    public List<PurchaseOrderBatchRecord> getPurchaseOrderBatchRecords() {
        return purchaseOrderBatchRecords;
    }

    public void setPurchaseOrderBatchRecords(List<PurchaseOrderBatchRecord> purchaseOrderBatchRecords) {
        this.purchaseOrderBatchRecords = purchaseOrderBatchRecords;
    }

    // Convenience alias methods for backup/restore routines
    public List<PromisePaymentAllocation> getPromiseAllocations() {
        return promisePaymentAllocations;
    }

    public void setPromiseAllocations(List<PromisePaymentAllocation> promiseAllocations) {
        this.promisePaymentAllocations = promiseAllocations;
    }

    public List<PurchaseOrderReceipt> getPoReceipts() {
        return purchaseOrderReceipts;
    }

    public void setPoReceipts(List<PurchaseOrderReceipt> poReceipts) {
        this.purchaseOrderReceipts = poReceipts;
    }

    public List<PurchaseOrderBatchRecord> getPoBatches() {
        return purchaseOrderBatchRecords;
    }

    public void setPoBatches(List<PurchaseOrderBatchRecord> poBatches) {
        this.purchaseOrderBatchRecords = poBatches;
    }
}
