const CURRENCY_DECIMALS: Record<string, number> = {
  USD: 2,
  EUR: 2,
  GBP: 2,
  CAD: 2,
  JPY: 0,
};

const CURRENCY_SYMBOLS: Record<string, string> = {
  USD: "$",
  EUR: "€",
  GBP: "£",
  CAD: "CA$",
  JPY: "¥",
};

/**
 * Formats integer minor units (e.g. cents) into a currency string without floating-point math.
 */
export function formatMinorUnits(amountMinor: number, currency: string = "USD"): string {
  const code = currency.toUpperCase();
  const decimals = CURRENCY_DECIMALS[code] ?? 2;
  const symbol = CURRENCY_SYMBOLS[code] ?? `${code} `;
  const negative = amountMinor < 0;
  const abs = Math.abs(Math.trunc(amountMinor));

  if (decimals === 0) {
    const formatted = abs.toLocaleString("en-US");
    return `${negative ? "-" : ""}${symbol}${formatted}`;
  }

  const divisor = 10 ** decimals;
  const whole = Math.floor(abs / divisor);
  const fraction = String(abs % divisor).padStart(decimals, "0");
  return `${negative ? "-" : ""}${symbol}${whole.toLocaleString("en-US")}.${fraction}`;
}
