"""BlueTTS for George: one line of JSON in ({text, voice}), one out ({wav} or {error}).

Written out and started by blue.rs. It ends when George does, as its input closes.
"""
import base64
import io
import json
import os
import re
import sys

# Libraries print as they please; George reads only what's said here.
out = os.fdopen(os.dup(1), "w", encoding="utf-8")
os.dup2(2, 1)
sys.stdin.reconfigure(encoding="utf-8")
code, models = sys.argv[1], sys.argv[2]

import soundfile as sf  # noqa: E402
from blue_onnx import limit_peak, load_text_to_speech, load_voice_style  # noqa: E402

tts = load_text_to_speech(models, renikud_path=os.path.join(models, "hebrew.onnx"))
styles = {}

LATIN = re.compile(r"[A-Za-z][A-Za-z0-9 .'\-]*[A-Za-z0-9]|[A-Za-z]")
COMMON = {
    "en": "the and is to of you it in that for was with on have this i",
    "es": "el la los las de que y en un una es por con para está lo",
    "it": "il la di che e un una è per con sono non gli del le ho",
    "de": "der die das und ist ich nicht ein eine zu mit auf für den sie es",
}
COMMON = {lang: set(words.split()) for lang, words in COMMON.items()}


def language(text):
    """One of the five it speaks. Hebrew by its letters, the others by their small words."""
    if re.search("[\u05d0-\u05ea]", text):
        return "he"
    words = re.findall(r"\w+", text.lower())
    return max(COMMON, key=lambda lang: sum(w in COMMON[lang] for w in words))


def say(text, voice):
    if voice not in styles:
        styles[voice] = load_voice_style([os.path.join(code, "voices", voice + ".json")])
    lang = language(text)
    if lang == "he":
        text = LATIN.sub(lambda m: f"<en>{m.group(0)}</en>", text)
    wav, _ = tts(text, lang=lang, style=styles[voice], total_step=5, normalize_text=True)
    wav = limit_peak(wav[0] if wav.ndim == 2 else wav)
    sound = io.BytesIO()
    sf.write(sound, wav, tts.sample_rate, format="WAV", subtype="PCM_16")
    return base64.b64encode(sound.getvalue()).decode()


print(json.dumps({"ready": True}), file=out, flush=True)
for line in sys.stdin:
    try:
        asked = json.loads(line)
        answer = {"wav": say(asked["text"], asked["voice"])}
    except Exception as e:  # One sentence it can't say shouldn't end the rest.
        answer = {"error": f"{type(e).__name__}: {e}"[:300]}
    print(json.dumps(answer), file=out, flush=True)
