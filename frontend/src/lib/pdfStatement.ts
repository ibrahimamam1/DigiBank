import { jsPDF } from "jspdf";
import { formatMinorUnits } from "./money";
import type { MonthlyStatementResponse } from "../types/banking";

/**
 * Generates and downloads a formatted PDF monthly account statement completely client-side.
 */
export function downloadMonthlyStatementPdf(statement: MonthlyStatementResponse): void {
  const doc = new jsPDF({ unit: "pt", format: "letter" });
  const monthLabel = String(statement.month).padStart(2, "0");

  doc.setFont("helvetica", "bold");
  doc.setFontSize(18);
  doc.text("DigiBank Core — Monthly Account Statement", 40, 48);

  doc.setFont("helvetica", "normal");
  doc.setFontSize(10);
  doc.text(`Account: ${statement.accountNumber} (${statement.currency})`, 40, 70);
  doc.text(`Statement Period: ${statement.year}-${monthLabel} (UTC)`, 40, 86);

  doc.setFont("helvetica", "bold");
  doc.text(
    `Opening: ${formatMinorUnits(statement.openingBalanceMinor, statement.currency)}   |   ` +
      `Credits: +${formatMinorUnits(statement.totalCreditsMinor, statement.currency)}   |   ` +
      `Debits: -${formatMinorUnits(statement.totalDebitsMinor, statement.currency)}   |   ` +
      `Closing: ${formatMinorUnits(statement.closingBalanceMinor, statement.currency)}`,
    40,
    112
  );

  doc.line(40, 124, 572, 124);

  let y = 144;
  doc.setFontSize(9);
  doc.text("Date", 40, y);
  doc.text("Type", 125, y);
  doc.text("Description", 195, y);
  doc.text("Amount", 435, y);
  doc.text("Balance", 510, y);
  y += 12;
  doc.line(40, y, 572, y);
  y += 16;

  doc.setFont("helvetica", "normal");
  if (statement.lines.length === 0) {
    doc.text("No settled ledger entries recorded during this statement period.", 40, y);
  } else {
    for (const line of statement.lines) {
      if (y > 740) {
        doc.addPage();
        y = 48;
      }
      const dateStr = new Date(line.createdAt).toISOString().slice(0, 10);
      const sign = line.direction === "CREDIT" ? "+" : "-";
      const amtStr = `${sign}${formatMinorUnits(line.amountMinor, statement.currency)}`;
      const balStr = formatMinorUnits(line.balanceAfterMinor, statement.currency);
      const desc = line.description.length > 42 ? `${line.description.slice(0, 39)}...` : line.description;

      doc.text(dateStr, 40, y);
      doc.text(line.referenceType, 125, y);
      doc.text(desc, 195, y);
      doc.text(amtStr, 435, y);
      doc.text(balStr, 510, y);
      y += 16;
    }
  }

  doc.save(`DigiBank-Statement-${statement.accountNumber}-${statement.year}-${monthLabel}.pdf`);
}
