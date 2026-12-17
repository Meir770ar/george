import { t, UI_LANGUAGES } from "../i18n";
import { useStore } from "../store";

/** The app's language: the system's, or one picked from the list. */
export function LanguageSelect() {
  const uiLanguage = useStore((s) => s.settings.uiLanguage);
  const setSetting = useStore((s) => s.setSetting);
  return (
    <select value={uiLanguage} aria-label={t("App language")} onChange={(e) => setSetting("uiLanguage", e.target.value)}>
      <option value="auto">{t("Same as the system")}</option>
      {UI_LANGUAGES.map(([code, name]) => (
        <option key={code} value={code} lang={code}>
          {name}
        </option>
      ))}
    </select>
  );
}
