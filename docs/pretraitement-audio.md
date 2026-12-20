# Prétraitement audio et réglage de la VAD pour les voix faibles

Statut : **option, non activée par défaut.** Aucun modèle par défaut ne filtre l'audio. Rien n'a été mesuré sur de vrais enregistrements du boîtier : le filtre ne devient le comportement par défaut que si l'évaluation A/B ci-dessous le justifie.

## Ce que fait le modèle Claude aujourd'hui

Le modèle « complet » et le modèle « plusieurs fichiers » de Claude demandent à `faster-whisper` : modèle `medium`, `int8`, détection de langue, `vad_filter=True`. Ils donnent aussi la commande d'installation `pip install "faster-whisper==1.2.1" "av<19"` (PyAV 19 est incompatible avec faster-whisper 1.2.1) et un repli de décodage ffmpeg sans filtre (`-f f32le -ac 1 -ar 16000`) si `decode_audio` échoue : ce repli n'est pas le prétraitement décrit plus bas. Rien d'autre n'est imposé : `condition_on_previous_text`, `vad_parameters` et la température restent aux valeurs par défaut de la version installée.

Valeurs par défaut relevées dans le code de faster-whisper 1.2.1 (`faster_whisper/vad.py`, `VadOptions`, et `transcribe.py`) :

| Réglage | Défaut en 1.2.1 |
|---|---|
| `vad_filter` | `True` |
| `threshold` | 0.5 |
| `neg_threshold` | `None` |
| `min_speech_duration_ms` | 0 |
| `min_silence_duration_ms` | 2000 |
| `speech_pad_ms` | 400 |
| `condition_on_previous_text` | `True` |

Elles peuvent changer d'une version à l'autre : le modèle demande à Claude de lire `VadOptions()` dans la version installée.

## Pourquoi pas de débruitage

- Débruiter avant Whisper (MetricGAN, SAM-Audio, et par extension RNNoise, DeepFilterNet, `afftdn`) dégrade le taux d'erreur de mots dans la plupart des études récentes. Aucun modèle par défaut ne le fait.
- Les hallucinations de Whisper viennent surtout des passages sans parole : la VAD compte plus que le filtre.

Références (indiquées par le demandeur ; je n'ai pas pu les ouvrir depuis cet environnement, les numéros sont à vérifier) :

- arXiv 2512.17562 : effet du débruitage sur le taux d'erreur de mots de Whisper.
- arXiv 2603.04710 : effet du débruitage sur le taux d'erreur de mots de Whisper.
- arXiv 2402.08021 : « Careless Whisper », hallucinations de Whisper.
- arXiv 2501.11378 : hallucinations de Whisper sur les passages sans parole.

## Baisser la VAD si des voix faibles sont coupées

Déjà dans les modèles par défaut de Claude, et seulement si Claude constate que des voix faibles sont coupées : `threshold` par pas de 0.05 sans descendre sous 0.30, `speech_pad_ms` par pas de 100 sans dépasser 800, puis contrôle qu'aucun passage sans parole n'est devenu une phrase. Ces bornes sont une proposition prudente, pas une valeur issue d'une mesure.

## Étape de prétraitement facultative

À coller dans un modèle personnalisé (Réglages › Traitement › Avancé), juste avant l'étape qui lance faster-whisper, puis à adapter dans la numérotation. Le modèle par défaut ne la contient pas.

```text
Prétraitement facultatif, seulement si ffmpeg est disponible dans ton espace de travail (vérifie avec `ffmpeg -version`). Sinon, saute cette étape sans erreur et transcris le MP3 d'origine.
Pour chaque partie du dossier « .parties » (ou pour le MP3 entier s'il n'y a pas de parties), fais un fichier temporaire :
ffmpeg -i <partie>.mp3 -af "highpass=f=80,dynaudnorm=f=250:g=15:m=10" -ar 16000 -ac 1 <partie>.wav
N'utilise aucun débruitage (ni afftdn, ni arnndn, ni IA). Compare la durée de chaque WAV à celle de sa partie (ffprobe) : si elles diffèrent de plus de 0,1 s, jette ce WAV et utilise la partie d'origine. Colle ensuite les WAV dans l'ordre en un seul fichier et transcris-le d'un seul tenant. Ces fichiers restent temporaires : ne les dépose pas dans Drive et ne modifie jamais le MP3 d'origine.
```

- WAV 16 kHz mono : le format natif de Whisper, donc pas de ré-encodage MP3 avec perte.
- Le filtre est appliqué partie par partie : `highpass` et `dynaudnorm` ne changent pas la durée, les horodatages restent alignés. La vérification de durée le contrôle.
- Le découpage en parties de la version 0.15.0 n'est pas modifié.

## Évaluation A/B

À faire sur un même enregistrement, par un message collé à la main dans claude.ai (le message est à coller avec le lien Drive du MP3, ou du dossier `.parties`) :

```text
Compare deux transcriptions de cet enregistrement. Ne dépose dans Drive que le fichier <nom>.ab.md ; ne modifie ni le MP3, ni un VTT, ni un MD existants.
1. Télécharge l'audio avec le connecteur Google Drive (si c'est un dossier de parties, toutes les parties dans l'ordre).
2. Version A : transcris l'original avec faster-whisper (modèle medium, int8, détection de langue, vad_filter=True), sans autre réglage.
3. Version B : applique le prétraitement ffmpeg ci-dessus, puis transcris avec exactement les mêmes réglages que A. Si ffmpeg n'est pas disponible, écris « ffmpeg indisponible » et arrête-toi.
4. Compare A et B :
   - mots manquants dans chaque version par rapport à l'autre (10 exemples avec l'horodatage) ;
   - hallucinations : segments présents dans une version seulement et sans parole audible à cet endroit ;
   - segments vides ou quasi vides ;
   - nombre de segments et durée totale de parole couverte.
5. Écris <nom>.ab.md avec un tableau A/B et ces exemples. Ne conclus pas à partir d'un seul enregistrement.
```

Règle de décision proposée : le filtre ne devient le comportement par défaut que si, sur au moins cinq vrais enregistrements dont des voix faibles et des cas normaux, B est meilleur ou égal à A sur les voix faibles et jamais moins bon sur les cas normaux (mots manquants, hallucinations, segments vides). Le nombre de cinq est une proposition. Sinon le filtre reste une option.
