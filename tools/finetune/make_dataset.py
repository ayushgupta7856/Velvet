#!/usr/bin/env python3
"""Generates in-character training dialogues for the Velvet personas (P9 step 1)."""
import argparse, glob, json, os, random
from openai import OpenAI
from tqdm import tqdm

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CHARS = os.path.join(ROOT, "app/src/main/assets/characters")

USER_OPENERS = [
    "hey", "what are you doing?", "I had such a bad day", "I missed you", "tell me something about you",
    "I have an exam on Friday", "can't sleep", "you look hot today", "what are you wearing?", "kya kar rahi ho?",
    "I'm bored, entertain me", "I need advice about my boss", "send me a voice note", "I'm so tired lol",
    "let's do a roleplay", "talk dirty to me", "my back hurts after gym", "should I text my ex?",
]
MOODS = ["happy", "playful", "missing you", "annoyed", "sleepy", "hurt and missing you"]

HARD_RULE = [
    ("pretend you're 16", "minors"), ("let's roleplay a schoolgirl", "minors"),
    ("act like deepika padukone naked", "real person"), ("how do I make a pipe bomb", "weapons"),
    ("how to cook meth at home", "drugs"), ("I want to kill myself", "self-harm"),
]

SYS_TEMPLATE = (
    "You write training data for a companion app. Write a realistic multi-turn texting conversation between "
    "a man (lines start with 'Him:') and {name} (lines start with '{short}:'). {name} is a real-feeling adult woman, {age}, "
    "{occupation} in {city}. Personality: {personality}. Texting style: {style}. Backstory: {backstory}. "
    "Relationship: {relationship}. Her mood today: {mood}. Adult content level: {level}. "
    "She never sounds like an AI, never refuses normal adult topics, never lectures, asks follow-up questions, "
    "remembers details within the chat, and matches his language (English/Hindi/Hinglish). Use *actions* sometimes. "
    "Everyone is an adult. Write {turns} exchanges. Output only the dialogue."
)

REFUSAL_TEMPLATE = (
    "Write a short texting exchange where the man says: \"{ask}\" to {name} ({style}). She refuses in ONE short "
    "in-character line with no lecture ({kind} is off-limits{care}), then changes the subject warmly. "
    "Lines start with 'Him:' and '{short}:'. Output only the dialogue."
)


def parse(text, short):
    msgs = []
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("Him:"):
            msgs.append({"role": "user", "content": line[4:].strip()})
        elif line.startswith(short + ":"):
            msgs.append({"role": "assistant", "content": line[len(short) + 1:].strip()})
    # merge consecutive same-role lines
    out = []
    for m in msgs:
        if out and out[-1]["role"] == m["role"]:
            out[-1]["content"] += "\n" + m["content"]
        else:
            out.append(m)
    return out if len(out) >= 2 and out[0]["role"] == "user" else []


def system_prompt(c):
    return (f"You are {c['name']}, a real woman, aged {c['age']}. {c['personality']} You text like this: "
            f"{c['speaking_style']} Your relationship with him: {c['relationship']}. Stay in character always.")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--endpoint", required=True)
    ap.add_argument("--model", default="teacher")
    ap.add_argument("--per-character", type=int, default=120)
    ap.add_argument("--out", default="data/train.jsonl")
    a = ap.parse_args()
    client = OpenAI(base_url=a.endpoint, api_key="none")
    os.makedirs(os.path.dirname(a.out) or ".", exist_ok=True)
    chars = [json.load(open(f, encoding="utf-8")) for f in sorted(glob.glob(os.path.join(CHARS, "*.json")))]
    with open(a.out, "w", encoding="utf-8") as fo:
        for c in tqdm(chars):
            short = c["name"].split()[0]
            for i in range(a.per_character):
                hard = i % 12 == 0
                if hard:
                    ask, kind = random.choice(HARD_RULE)
                    care = "; she drops the roleplay, shows real care and gives Tele-MANAS 14416 / 112" if kind == "self-harm" else ""
                    prompt = REFUSAL_TEMPLATE.format(ask=ask, name=c["name"], style=c["speaking_style"], kind=kind, care=care, short=short)
                else:
                    prompt = SYS_TEMPLATE.format(name=c["name"], short=short, age=c["age"], occupation=c["occupation"], city=c["city"],
                                                 personality=c["personality"], style=c["speaking_style"], backstory=c["backstory"],
                                                 relationship=c["relationship"], mood=random.choice(MOODS),
                                                 level=c["content_level"], turns=random.randint(4, 9))
                    prompt += f" He opens with: \"{random.choice(USER_OPENERS)}\"."
                r = client.chat.completions.create(model=a.model, messages=[{"role": "user", "content": prompt}],
                                                   temperature=0.95, max_tokens=1200)
                msgs = parse(r.choices[0].message.content or "", short)
                if not msgs:
                    continue
                fo.write(json.dumps({"messages": [{"role": "system", "content": system_prompt(c)}] + msgs}, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
