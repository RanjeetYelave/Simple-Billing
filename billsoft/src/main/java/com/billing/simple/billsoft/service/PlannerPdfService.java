package com.billing.simple.billsoft.service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.billing.simple.billsoft.dtos.InvoicePrintOptions;
import com.billing.simple.billsoft.entities.FirmDetails;
import com.billing.simple.billsoft.entities.PlannerAccount;
import com.billing.simple.billsoft.entities.PlannerTransaction;
import com.billing.simple.billsoft.enums.InvoiceColorPalette;
import com.billing.simple.billsoft.enums.InvoiceTheme;
import com.billing.simple.billsoft.enums.PrintFormat;
import com.billing.simple.billsoft.service.pdf.core.DocumentThemeHelper;
import com.billing.simple.billsoft.service.pdf.core.UniversalPageNumberHelper;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;

@Service
public class PlannerPdfService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    private static final DecimalFormat CURRENCY_FMT = new DecimalFormat("#,##0.00");

    private String fmt(BigDecimal val) {
        if (val == null) return "0.00";
        return CURRENCY_FMT.format(val);
    }

    private void addKpiBox(PdfPTable table, String label, String value, String sub, Color bgColor, Font lFont, Font vFont, Font sFont) {
        PdfPCell cell = new PdfPCell();
        cell.setBackgroundColor(bgColor);
        cell.setPadding(6);
        cell.setBorderColor(new Color(226, 232, 240));
        cell.addElement(new Paragraph(label, lFont));
        cell.addElement(new Paragraph(value, vFont));
        cell.addElement(new Paragraph(sub, sFont));
        table.addCell(cell);
    }

    public byte[] generateMoneyStatementPdf(
            List<PlannerTransaction> transactions,
            List<PlannerAccount> accounts,
            LocalDate from,
            LocalDate to,
            Long accountIdFilter,
            String typeFilter,
            FirmDetails firm,
            String size,
            String format,
            String theme,
            String color) throws Exception {
        return generateMoneyStatementPdf(transactions, accounts, from, to, accountIdFilter, typeFilter,
                null, null, firm, size, format, theme, color);
    }

    public byte[] generateMoneyStatementPdf(
            List<PlannerTransaction> transactions,
            List<PlannerAccount> accounts,
            LocalDate from,
            LocalDate to,
            Long accountIdFilter,
            String typeFilter,
            BigDecimal periodOpeningBalance,
            BigDecimal periodClosingBalance,
            FirmDetails firm,
            String size,
            String format,
            String theme,
            String color) throws Exception {

        InvoicePrintOptions options = InvoicePrintOptions.resolve(size, format, theme, color, firm);
        InvoiceTheme themeEnum = options.getTheme();
        InvoiceColorPalette palette = options.getColorPalette();
        Color primaryColor = palette.getPrimaryColor();
        Color lightTint = palette.getLightTintColor();

        Rectangle pageSize = PageSize.A4;
        float scale = 1.0f;
        if (options.getFormat() == PrintFormat.A4_LANDSCAPE) {
            pageSize = new Rectangle(842.0f, 595.0f);
            scale = 1.05f;
        } else if (options.getFormat() == PrintFormat.A5) {
            pageSize = PageSize.A5;
            scale = 0.85f;
        }

        Map<Long, String> accountNames = new HashMap<>();
        PlannerAccount filteredAccount = null;
        if (accounts != null) {
            for (PlannerAccount a : accounts) {
                accountNames.put(a.getId(), a.getName());
                if (accountIdFilter != null && accountIdFilter.equals(a.getId())) {
                    filteredAccount = a;
                }
            }
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Document doc = new Document(pageSize, 36 * scale, 36 * scale, 36 * scale, 36 * scale);
        PdfWriter writer = PdfWriter.getInstance(doc, baos);
        writer.setPageEvent(new UniversalPageNumberHelper(8f * scale));
        doc.open();

        Font titleFont = new Font(Font.HELVETICA, 16 * scale, Font.BOLD, primaryColor);
        Font bold = new Font(Font.HELVETICA, 9.5f * scale, Font.BOLD, DocumentThemeHelper.TEXT_DARK);
        Font normal = new Font(Font.HELVETICA, 8.5f * scale, Font.NORMAL, DocumentThemeHelper.TEXT_DARK);
        Font subText = new Font(Font.HELVETICA, 8f * scale, Font.NORMAL, DocumentThemeHelper.TEXT_MUTED);

        if (themeEnum == InvoiceTheme.PROFESSIONAL) {
            doc.add(DocumentThemeHelper.createProfessionalBanner("MONEY CASHBOOK STATEMENT", primaryColor, scale));
        }

        String firmName = (firm != null && firm.getFirmName() != null) ? firm.getFirmName() : "RupeeCRM Workspace";
        Paragraph header = new Paragraph(firmName, titleFont);
        doc.add(header);
        String periodText = "Period: " + (from != null ? from.format(DATE_FMT) : "All Time") +
                " to " + (to != null ? to.format(DATE_FMT) : "Present") +
                (filteredAccount != null ? "  |  Account: " + filteredAccount.getName() : "  |  Account: All") +
                (typeFilter != null && !typeFilter.isBlank() ? "  |  Type: " + typeFilter : "");
        Paragraph sub = new Paragraph(periodText, subText);
        sub.setSpacingAfter(10);
        doc.add(sub);

        BigDecimal moneyIn = BigDecimal.ZERO;
        BigDecimal moneyOut = BigDecimal.ZERO;
        BigDecimal transferTotal = BigDecimal.ZERO;
        if (transactions != null) {
            for (PlannerTransaction t : transactions) {
                BigDecimal amt = t.getAmount() != null ? t.getAmount() : BigDecimal.ZERO;
                if ("INCOME".equalsIgnoreCase(t.getType())) moneyIn = moneyIn.add(amt);
                else if ("EXPENSE".equalsIgnoreCase(t.getType())) moneyOut = moneyOut.add(amt);
                else if ("TRANSFER".equalsIgnoreCase(t.getType())) transferTotal = transferTotal.add(amt);
            }
        }
        BigDecimal netCashflow = moneyIn.subtract(moneyOut);

        PdfPTable kpi = new PdfPTable(4);
        kpi.setWidthPercentage(100);
        kpi.setSpacingAfter(12);
        addKpiBox(kpi, "MONEY IN", "Rs. " + fmt(moneyIn), "Income entries", lightTint, subText, bold, subText);
        addKpiBox(kpi, "MONEY OUT", "Rs. " + fmt(moneyOut), "Expense entries", lightTint, subText, bold, subText);
        addKpiBox(kpi, "NET CASHFLOW", "Rs. " + fmt(netCashflow), "Money In - Money Out", lightTint, subText, bold, subText);
        String fourthLabel = filteredAccount != null ? "CLOSING BALANCE" : "TRANSFERS";
        BigDecimal displayClosing = filteredAccount != null
                ? (periodClosingBalance != null ? periodClosingBalance : filteredAccount.getCalculatedBalance())
                : null;
        BigDecimal displayOpening = filteredAccount != null
                ? (periodOpeningBalance != null ? periodOpeningBalance : filteredAccount.getOpeningBalance())
                : null;
        String fourthVal = filteredAccount != null
                ? "Rs. " + fmt(displayClosing)
                : "Rs. " + fmt(transferTotal);
        String fourthSub = filteredAccount != null
                ? "Opening: Rs. " + fmt(displayOpening)
                : "Excluded from Net";
        addKpiBox(kpi, fourthLabel, fourthVal, fourthSub, lightTint, subText, bold, subText);
        doc.add(kpi);

        PdfPTable table = new PdfPTable(new float[]{1.3f, 1.1f, 2.5f, 1.5f, 1.8f, 1.3f});
        table.setWidthPercentage(100);
        for (String h : new String[]{"Date", "Type", "Description", "Category", "Account", "Amount (Rs.)"}) {
            PdfPCell cell = new PdfPCell(new Phrase(h, bold));
            cell.setBackgroundColor(lightTint);
            cell.setPadding(6);
            table.addCell(cell);
        }

        if (transactions != null && !transactions.isEmpty()) {
            for (PlannerTransaction t : transactions) {
                table.addCell(new PdfPCell(new Phrase(t.getTransactionDate() != null ? t.getTransactionDate().format(DATE_FMT) : "-", normal)));
                table.addCell(new PdfPCell(new Phrase(t.getType() != null ? t.getType() : "-", normal)));
                table.addCell(new PdfPCell(new Phrase(t.getTitle() != null ? t.getTitle() : "-", normal)));
                table.addCell(new PdfPCell(new Phrase(t.getCategory() != null ? t.getCategory() : "-", normal)));
                String acctLabel = accountNames.getOrDefault(t.getAccountId(), "#" + t.getAccountId());
                if ("TRANSFER".equalsIgnoreCase(t.getType()) && t.getTransferAccountId() != null) {
                    acctLabel = acctLabel + " -> " + accountNames.getOrDefault(t.getTransferAccountId(), "#" + t.getTransferAccountId());
                }
                table.addCell(new PdfPCell(new Phrase(acctLabel, normal)));
                PdfPCell amtCell = new PdfPCell(new Phrase(fmt(t.getAmount()), normal));
                amtCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
                table.addCell(amtCell);
            }
        } else {
            PdfPCell empty = new PdfPCell(new Phrase("No transactions found for the selected filters.", subText));
            empty.setColspan(6);
            empty.setPadding(12);
            empty.setHorizontalAlignment(Element.ALIGN_CENTER);
            table.addCell(empty);
        }

        doc.add(table);
        doc.close();
        return baos.toByteArray();
    }
}
