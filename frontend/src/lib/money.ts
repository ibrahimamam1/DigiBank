const CURRENCY_DECIMALS: Record<string, number> = {
  XAF: 0,
  USD: 2,
  EUR: 2,
  GBP: 2,
  CAD: 2,
  JPY: 0,
};

const CURRENCY_SYMBOLS: Record<string, string> = {
  XAF: "FCFA ",
  USD: "$",
  EUR: "€",
  GBP: "£",
  CAD: "CA$",
  JPY: "¥",
};

/**
 * Formats integer minor units (e.g. cents) into a currency string without floating-point math.
 */
export function formatMinorUnits(amountMinor: number, currency: string = "XAF"): string {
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

/**
 * Parses a decimal string like "125.50" into exact integer minor units (12550) without float math.
 */
export function parseToMinorUnits(input: string, currency: string = "XAF"): number | null {
  const trimmed = input.trim();
  if (!/^\d+(\.\d+)?$/.test(trimmed)) {
    return null;
  }
  const decimals = CURRENCY_DECIMALS[currency.toUpperCase()] ?? 2;
  const [wholePart, fracPart = ""] = trimmed.split(".");
  if (fracPart.length > decimals) {
    return null;
  }
  const paddedFrac = fracPart.padEnd(decimals, "0");
  const minor = Number.parseInt(wholePart + paddedFrac, 10);
  if (!Number.isSafeInteger(minor) || minor <= 0) {
    return null;
  }
  return minor;
}
