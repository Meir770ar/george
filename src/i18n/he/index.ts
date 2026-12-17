// Hebrew, one table per part of the app, merged here. Keys are the English text exactly.
import { CHAT } from "./chat";
import { ONBOARDING } from "./onboarding";
import { RUST } from "./rust";
import { SETTINGS } from "./settings";

export const HE: Record<string, string> = { ...RUST, ...ONBOARDING, ...CHAT, ...SETTINGS };
