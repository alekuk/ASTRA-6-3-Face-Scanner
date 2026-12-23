"""Проверка фразы активации на синтезированной речи. python3 check_wake_word.py папка_модели"""
import json, subprocess, sys, wave
from vosk import Model, KaldiRecognizer, SetLogLevel

SetLogLevel(-1)
model = Model(sys.argv[1])
words = ["салам", "алейкум", "ассаламу", "алейкам"]
print("in vocabulary:", {w: model.vosk_model_find_word(w) >= 0 for w in words})
grammar = json.dumps(["салам алейкум", "ассаламу алейкум", "[unk]"], ensure_ascii=False)

for phrase in ["салам алейкум", "салям алейкум", "ассаляму алейкум", "привет как дела", "салат на столе", "сколько времени", "алло мама"]:
    heard = []
    for speed in (130, 160):
        subprocess.run(["espeak-ng", "-v", "ru", "-s", str(speed), "-w", "raw.wav", phrase], check=True)
        subprocess.run(["sox", "raw.wav", "-r", "16000", "-c", "1", "-b", "16", "p.wav", "pad", "0.5", "1"], check=True)
        rec = KaldiRecognizer(model, 16000, grammar)
        rec.SetWords(True)
        with wave.open("p.wav") as f:
            while data := f.readframes(1600):
                rec.AcceptWaveform(data)
        result = json.loads(rec.FinalResult())
        heard.append((result.get("text"), [round(w["conf"], 2) for w in result.get("result", [])]))
    print(phrase, "->", heard)
