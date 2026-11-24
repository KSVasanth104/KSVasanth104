# Edit Plan: Special 01 "Whose Hill Is This?"

## Rendered version (Tamil, 61 s)
`sp01_whose_hill_is_this.mp4` is a finished Short built by `build_video.py` (`python3 build_video.py`, about 4 minutes):
- 10 stills (`images/`, Higgsfield GPT Image 2.6, made from `images/ref_sheet.png` for consistency) with slow camera moves and cross-fades.
- Tamil voices (`voice/`, ElevenLabs eleven_v4) with reverb on Murugan.
- A synthesised tanpura drone, temple bells, crowd murmur, heartbeat, clay crack and match strike.
- Burned-in Tamil + English captions, loudness-normalised to about −14 LUFS.

Edit the timings, captions or camera moves at the top of `build_video.py` and re-run.
The CapCut plan below still applies for a higher-end version (animated clips, real music and sound effects).

Vertical 1080×1920, 30 fps, 60 seconds. Final edit in CapCut.

## Files expected
```
clips/shot01.mp4 … clips/shot10.mp4   ← Midjourney animate, 5 s each (trim to the timings below)
voice/sp01_shotXX_<character>.mp3     ← ElevenLabs, file names from script.md section 5
subtitles_ta.srt, subtitles_en.srt    ← timed to the rendered version
```

## Timeline
| Shot | In–Out | Clip trim | Colour / mood | Sound effects | Music |
|---|---|---|---|---|---|
| 1 | 0:00–0:05 | full 5 s | Dusk purple-gold, light vignette (god's-eye POV) | Wind on the summit, distant crowd hum | Low tanpura drone starts |
| 2 | 0:05–0:11 | 5 s + 1 s freeze/slow | Warm gold | Temple bells, festival chatter | Soft nadaswaram melody |
| 3 | 0:11–0:16 | 5 s | Warm gold, the happiest colour in the film | Boys' laughter, stall bustle | Nadaswaram continues |
| 4 | 0:16–0:23 | 5 s + 2 s slow | **Shift to cool blue** | Police whistle, shouting walla, phone notification pings | Music drops to a tense drum pulse |
| 5 | 0:23–0:30 | 5 s, slow motion on the fall | Cool blue | **Clay crack** (hard, dry), then near-silence | Pulse stops on the crack |
| 6 | 0:30–0:35 | 5 s | Cold blue, desaturated | Distant crowd muffled, Raghu's breathing | Silence, then a single veena note |
| 7 | 0:35–0:41 | 5 s + 1 s | **Golden bloom**: white flash 4 frames, add a glow effect | Wind gust, temple bells, **peacock cry** | Choir/veena swell |
| 8 | 0:41–0:49 | 5 s + 3 s slow | Gold | Soft bell shimmer | Gentle veena under Murugan's voice |
| 9 | 0:49–0:55 | 5 s + 1 s | Gold returns to the whole frame | Match strike, flame whoosh, crowd quietens | Nadaswaram returns, hopeful |
| 10 | 0:55–1:00 | 5 s | Night gold, glow on feather | Distant peacock cry, one temple bell | Final chord + end card |

## Voice treatment
- **Murugan:** reverb (CapCut "Hall", ~20%) and a slight low boost. Keep it calm and unhurried.
- **Stranger:** no effects, slightly louder than the crowd so the line cuts through.
- **Raghu (shot 6):** whisper; lower the music to near zero under it.

## Captions
- Import `subtitles_ta.srt` (or `subtitles_en.srt`). Large bold white text with a dark outline, placed in the lower third, above the
  Shorts UI safe zone (keep text above ~1,500 px from the top).
- Murugan's lines in **gold** text; everyone else in white.
- End card (0:59–1:00): *God walks beside you, but you must walk.* 🪔

## Content-safety check before export
- No party flags, logos, readable banner text or real politicians anywhere in the frame.
- Dargah and temple are shown only as the peaceful skyline; no community is shown as the villain.
- Murugan's iconography is correct in every shot (vel, peacock, crown, glow) and nothing about him looks comic.

## Optional rough cut with ffmpeg (once all clips and voice files exist)
```bash
cd episodes/sp01_thiruparankundram_deepam
# 1) trim each clip to its slot length and normalise to 1080x1920 30fps
durs=(5 6 5 7 7 5 6 8 6 5)
for i in $(seq 1 10); do n=$(printf "%02d" $i); d=${durs[$((i-1))]}
  ffmpeg -y -i clips/shot$n.mp4 -vf "scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920,fps=30,tpad=stop_mode=clone:stop_duration=$d" \
    -t $d -an -c:v libx264 -pix_fmt yuv420p tmp_$n.mp4; done
# 2) concatenate
for n in 01 02 03 04 05 06 07 08 09 10; do echo "file 'tmp_$n.mp4'"; done > list.txt
ffmpeg -y -f concat -safe 0 -i list.txt -c copy video_only.mp4
# 3) burn in subtitles (audio is mixed in CapCut)
ffmpeg -y -i video_only.mp4 -vf "subtitles=subtitles_en.srt:force_style='FontSize=14,Outline=2,MarginV=120'" rough_cut.mp4
```
