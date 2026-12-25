export function redactSecretsInText(text: string): string {
  return text
    .replace(/([?&]key=)[^&\s"']*/gi, '$1***')
    .replace(/(\bkey=)[^\s&"']*/gi, '$1***')
    .replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]+/gi, '$1***');
}
