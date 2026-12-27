"""The soundtrack, made from scratch so there is nothing to license."""
import wave
import numpy as np

R = 44100


def write(path, duration, starts, in_step):
    n = int(R * duration)
    out = np.zeros(n)
    rng = np.random.default_rng(4)

    def add(at, sound, gain):
        i = int(at * R)
        sound = sound[: max(0, n - i)]
        out[i : i + len(sound)] += sound * gain

    def tone(freq, length, attack=0.01, decay=6.0):
        t = np.arange(int(R * length)) / R
        return np.sin(2 * np.pi * freq * t) * np.minimum(1, t / attack) * np.exp(-decay * t) * np.minimum(1, (length - t) / 0.05)

    def low_noise(length, cutoff):
        spectrum = np.fft.rfft(rng.standard_normal(int(R * length)))
        f = np.fft.rfftfreq(int(R * length), 1 / R)
        s = np.fft.irfft(spectrum / (1 + (f / cutoff) ** 4), int(R * length))
        return s / np.abs(s).max()

    def pad(at, length, notes, gain):
        t = np.arange(int(R * length)) / R
        env = np.minimum(1, t / 2.5) * np.minimum(1, (length - t) / 2.5)
        for f in notes:
            for detune in (0.997, 1, 1.004):
                add(at, (np.sin(2 * np.pi * f * detune * t) + 0.3 * np.sin(4 * np.pi * f * detune * t)) * env, gain / len(notes) / 3)

    quake, trapped, street, mesh, reach, fire, wide, rescuer, near, siren, found, crowd, more, alone, bangla, update, end = starts
    # the earthquake
    t = np.arange(int(R * 6.5)) / R
    add(quake + 1.8, low_noise(6.5, 90) * np.minimum(1, t / 0.6) * np.exp(-0.45 * np.maximum(0, t - 3)), 0.85)
    for at in (3.4, 4.1, 4.6, 5.3):
        add(quake + at, low_noise(1.6, 500) * np.exp(-3.5 * np.arange(int(R * 1.6)) / R), 0.5)
    add(0, low_noise(duration, 260), 0.035)  # wind
    # music: uneasy, then opening up
    pad(trapped, street - trapped + 2, [110, 130.81, 164.81], 0.26)
    pad(street, mesh - street + 2, [87.31, 130.81, 174.61, 220], 0.28)
    pad(mesh, rescuer - mesh + 2, [98, 146.83, 196, 246.94], 0.3)
    pad(rescuer, siren - rescuer + 2, [110, 164.81, 220, 261.63], 0.28)
    pad(siren, found - siren + 2, [82.41, 123.47, 164.81], 0.2)
    pad(found, crowd - found + 2, [130.81, 196, 261.63, 329.63], 0.42)
    pad(crowd, more - crowd + 2, [87.31, 130.81, 174.61, 261.63], 0.26)
    pad(more, end - more + 2, [98, 146.83, 196, 293.66], 0.28)
    pad(end, duration - end, [130.81, 196, 261.63, 329.63], 0.34)
    # the SOS going out
    for at in np.arange(trapped + 7.4, street + 5, 1.82):
        add(at, tone(880, 0.6), 0.14)
    for at in np.arange(street + 5, mesh - 0.5, 2.0):
        add(at, tone(1174.66, 0.6), 0.16)
    for at, f in zip((0.1, 1.4, 2.8, 9.4, 10.8), (587.33, 659.25, 783.99, 987.77, 1174.66)):
        add(mesh + at, tone(f, 1.6, decay=3), 0.24)
    add(reach + 3.6, tone(783.99, 1.6, decay=3), 0.2)
    for i, at in enumerate(rng.uniform(1, 1 + in_step, 60)):  # out of step
        add(fire + at, tone([1567.98, 1760, 1975.53, 2349.32][i % 4], 0.25, decay=18), 0.05)
    for at in np.arange(np.ceil(in_step / 2.4) * 2.4 + 1, 13.4, 2.4):  # together
        for f in (587.33, 880, 1174.66):
            add(fire + at, tone(f, 1.4, decay=4), 0.12)
    for i, at in enumerate(np.arange(3.9, 17.4, 0.9)):  # a call every quarter of an hour, more together each time
        for f in (587.33, 880, 1174.66)[: 1 + i // 5]:
            add(wide + at, tone(f, 0.8, decay=6), 0.05 + 0.005 * i)
    for i, at in enumerate(np.geomspace(1.4, 0.18, 14).cumsum()):  # closer and closer
        if at < siren - near - 0.5:
            add(near + at, tone(700 + 30 * i, 0.3, decay=12), 0.16)
    # the app's own siren: three 3 kHz beeps every eight seconds
    b = np.arange(int(R * 0.6)) / R
    beep = np.sin(2 * np.pi * 3000 * b) * np.minimum(1, np.minimum(b, 0.6 - b) / 0.01)
    for start in (4.6, 12.6):
        for i in range(3):
            if siren + start + i < found - 0.6:
                add(siren + start + i, beep, 0.17)
    for at in (9.6, 9.95, 10.3, 11.4, 11.75):  # she knocks back
        add(siren + at, tone(190, 0.25, 0.002, 22) + 0.5 * tone(420, 0.25, 0.002, 30), 0.6)
    for i in range(3):  # the alarm that asks if you are OK
        add(alone + 0.9 + i, beep, 0.1)
    for i, f in enumerate((523.25, 659.25, 783.99, 1046.5)):
        add(found + 1.4 + i * 0.16, tone(f, 2.5, decay=1.6), 0.13)
        add(crowd + 9.8 + i * 0.12, tone(f * 0.75, 2, decay=2), 0.12)
    out *= np.minimum(1, np.minimum(np.arange(n), np.arange(n)[::-1]) / (R * 0.8))
    out = np.tanh(out * 1.3)
    out = out / np.abs(out).max() * 0.85
    with wave.open(path, "wb") as f:
        f.setnchannels(1)
        f.setsampwidth(2)
        f.setframerate(R)
        f.writeframes((out * 32767).astype("<i2").tobytes())
