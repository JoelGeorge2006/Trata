# CP1 evidence (base + sim)

Captured 2026-11-29 on macOS (arm64), Python 3.14, Chrome headless 1400×820. Base on `python -m sim demo30` (TRATA_DEV=1), Piper speech on.

| File | What it shows |
|---|---|
| `cp1-1-demo-card.jpg` | demo30 at ~24 s: the demo card and pin, ✓ victim confirmed, phone offline – case beacon active, 🫀 signs of life |
| `cp1-2-ack-delivered.jpg` | After "Send rescue ACK" (ETA 15, instruction 1): `ACK 4A2F 2 15 1` sent, `TXOK 4A2F 11 2` on the next beacon → delivered |
| `cp1-3-hindi.jpg` | Same card with the HI toggle |
| `cp1-4-crowd20.jpg` | crowd20: 20 victims, critical first |
| `cp1-5-no-fix.jpg` | no_fix: sentinel locations ringed around the base marker with "Location unknown" |

## Base log of the CP1 run (speech + serial)

```
16:42:37,676 trata.speech INFO speak [piper/en]: New SOS. Building collapse. Three people, one injured, floor three. Diabetic, needs insulin. Critical.
16:42:46,061 trata.speech INFO speak [piper/en]: Victim four-A-two-F: SOS confirmed by victim.
16:42:53,677 trata.speech INFO speak [piper/en]: Victim four-A-two-F: phone offline. Case beacon active. Signs of life detected.
16:42:58,541 trata.serial INFO host > ACK 4A2F 2 15 1
```

## Simulator side

```
sim > HELLO trata-base fw=sim-1.0 f=866000000 sf=9 bw=125
sim > HELLO trata-base fw=sim-1.0 f=866000000 sf=9 bw=125
sim > RX 154A2F0807BB4F202E3FFF101E311CC6 rssi=-61 snr=9.6 t=12947
sim > RX 124A2F0907BB4F202E3FFF101D311C24 rssi=-63 snr=9.1 t=22948
sim > RX 144A2F0A73000300000000000000003E rssi=-63 snr=9.0 t=23548
sim < ACK 4A2F 2 15 1
sim > TXOK 4A2F 11 2
sim > TXOK 4A2F 12 2
```
