# Les assistants remplacent le traitement par serveur : conception

Statut : **à valider avant tout code.** Rien n'est modifié dans l'application tant que ce document n'est pas approuvé. Il remplace le §2 « Traitement manuel par assistant » de [`2026-12-07-traitement-assistant-design.md`](2026-12-07-traitement-assistant-design.md), qui supposait que le serveur resterait.

## 1. Ce qui est supprimé

**Aucun fichier VTT ou MD présent sur le téléphone ou sur Drive n'est touché.**

### Code (`app/src/main/java/top/supergeoff/dictee/`)

| Bloc | Fichiers |
|---|---|
| Clients HTTP | `TranscriptionClient.kt`, `SynthesisClient.kt` |
| Coordinateur, worker, file des tâches, relances | `TranscriptionCoordinator.kt`, `TranscriptionWorker.kt`, `TranscriptionWorkerRunner.kt`, `TranscriptionState.kt`, `SynthesisState.kt`, `SynthesisStorage.kt`, `TranscriptionPreparation.kt`, `TranscriptionAudio.kt`, `AutomaticProcessing.kt`, `RecoveryFinalization.kt` si elle ne sert qu'à cet enchaînement |
| Réglages, formulaires, clés | `TranscriptionSettings.kt` (dont `AndroidCredentialStore`), `TranscriptionSettingsForm.kt`, `SynthesisSettings.kt`, `SynthesisSettingsForm.kt` |
| Sélection et sujets | `SynthesisSelection.kt`, `RecordingSubject.kt` |
| Notifications de traitement serveur | la partie « résultat de tâche » de `ProcessingNotifications.kt` et `ProcessingResultNotice.kt` (le canal « Résultats des traitements » est réutilisé au §2.5) |
| Interface | `ui/AssistantsSection.kt` (remplacée par la rubrique Traitement), les sections Transcription et Synthèse de `ui/SettingsScreen.kt`, les boutons et menus « VTT + MD », « Créer le VTT », « Créer le MD », « Refaire le MD », « Refaire le VTT et le MD », « Relancer le MD », « Annuler la transcription / synthèse », « Retirer de la file », le rang de file et la barre « Transcription / Synthèse » |
| `AppState.kt` | `transcribe`, `cancelTranscription`, `retrySynthesis`, `processOne`, `reconcileProcessing`, `reconcileAutomaticProcessing`, les annonces d'exclusion, le test de connexion, la planification WorkManager |
| `RecordingPipeline.kt` / `RecordingState.kt` | actions `CREATE_*`, `RETRY_VTT`, `RETRY_MD`, `REDO_MD`, `CANCEL_*`, `REMOVE_FROM_QUEUE`, états « Transcription », « Synthèse n/3 », « Suspendue », « À configurer », « Ancien VTT », « VTT invalide » (remplacé par un texte sans jargon), filtres et badges propres au serveur |
| `Journal.kt` | sources `STT` et `LLM`, filtres « Transcription » et « Synthèse ». Les lignes ont huit heures de vie : aucune migration de journal. |
| Gradle / manifeste | dépendance `androidx.work` (seul usage : le worker), à vérifier au moment de la suppression ; l'`INTERNET` reste (Drive) |

### Tests

Supprimés avec leur code (JVM) : `TranscriptionClientTest`, `TranscriptionCoordinatorTest`, `TranscriptionWorkerRunnerTest`, `TranscriptionStateTest`, `TranscriptionPreparationTest`, `TranscriptionAudioTest`, `TranscriptionSettingsTest`, `TranscriptionSettingsFormTest`, `TranscriptionSettingsPresentationTest`, `TranscriptionJournalTest`, `SynthesisClientTest`, `SynthesisCoordinatorTest`, `SynthesisIntegrationTest`, `SynthesisSettingsTest`, `SynthesisSettingsFormTest`, `SynthesisStateTest`, `SynthesisStorageTest`, `SynthesisSelectionTest`, `SynthesisRecordingPresentationTest`, `AutomaticProcessingTest`, `AutomaticProcessingIntegrationTest`, `MdCreationFlowTest`, `RecordingSubjectTest`, `Dic25FindingsTest` (concurrence de la file serveur ; je vérifie qu'aucun constat ne touche le reste).
Supprimés (instrumentés) : `AndroidCredentialStoreTest`, `SynthesisCredentialStoreTest`, `SynthesisRecordingUiTest`, `SynthesisSettingsUiTest`, `TranscriptionSettingsUiTest`, `TranscriptionScheduleTest`, `AutomaticProcessingSettingsUiTest`.
Réécrits : `LocalStateTest`, `AppStateIntegrationTest`, `RecordingPipelineTest`, `RecordingStateTest`, `SwipeProcessingTest`, `SettingsRoutesTest`, `ProcessingNotificationsTest` (JVM et instrumenté), `PipelineCardUiTest`, `SpeakerRenamingTest` (le MD n'est plus refait par le serveur).
Conservés : `WebVttTest`, `SynthesisPromptTest`, `ComplementaryGlossaryTest`, `SpeakerNames*`, `Assistant*`, Drive, boîtier, suppressions.

### Ce qui reste, déplacé

- `SynthesisPrompt.kt` et son prompt par défaut : stockés dans `LocalState.synthesisPrompt` (au lieu de `synthesisSettings.prompt`).
- `ComplementaryGlossary.kt` : stocké dans `LocalState.glossary` (au lieu de `transcriptionSettings.glossary`).
- `WebVtt.kt`, `SpeakerNames*.kt`, lecture du VTT et du MD, `Markwon`, Drive, suppressions, « Libérer l'espace ».

## 2. Nouveau parcours, écran par écran

### 2.1 Une seule action : « Traiter avec <assistant> »

Pure logique, sans Android, testée d'abord : `AssistantFlow.kt`. Elle décide, pour un enregistrement, la **prochaine étape** parmi :

1. `RECOVER` : le MP3 n'est pas sur le téléphone mais il est sur le boîtier. Affichage « Récupération du MP3… ». Exige la liaison ouverte ; sinon l'action s'arrête avec « Le boîtier est hors de portée. Rapproche-le et réessaie. ».
2. `UPLOAD` : le MP3 n'est pas dans le dossier Drive de la destination courante. Affichage « Envoi du MP3 sur Drive… ». Envoi du **MP3 seul**, sans fenêtre : la demande d'envoi gagne un mode `MP3_ONLY` non persisté (`driveSendChoice` ne change pas).
3. `LAUNCH` : message construit, copié, Chrome ouvert. Affichage « Ouverture de Chrome… ». Le journal note `Claude : Note-….mp3`, jamais le message.
4. `WAIT` : l'attente est enregistrée (`assistantRequests`).

Les étapes sont enchaînées par `AppModel` ; l'étape en cours est un état **vif** (non persisté) publié dans l'interface. Une erreur d'une étape s'affiche dans la carte avec « Réessayer ». Si Drive n'est pas activé, l'action ouvre Réglages › Stockage et Google Drive avec « Active l'envoi vers Drive pour utiliser un assistant. ». Le droit `drive.readonly` est demandé au premier usage, comme aujourd'hui.

Le choix du message : VTT et MD absents → modèle **complet** ; VTT présent, MD absent → modèle **synthèse seule** (§2.6). Aucune ambiguïté pour l'utilisateur.

### 2.2 Fiche d'un enregistrement

- **Carte du parcours** : quatre étapes (Téléphone, Transcription, Synthèse, Drive : plus de « VTT » ni « MD » seuls). Une seule action principale, selon l'état :
  - erreur de récupération, MP3 à récupérer, MP3 à envoyer, VTT ou MD manquant : « Traiter avec <défaut> » (il refait ce qui manque, y compris après une erreur) ; lien secondaire « Utiliser <l'autre> » en dessous ;
  - tout est prêt, envoi à faire : « Envoyer sur Drive » (le parcours Drive existant) ;
  - sinon aucune action.
- **Icône « ? »** en haut à droite de la carte : rouvre la feuille d'aide (§2.3).
- **Pendant l'attente** : « Claude travaille sur cet enregistrement », « Depuis 14:32 », deux boutons « Vérifier maintenant » et « Annuler l'attente ». Le lien « Utiliser <l'autre> » est masqué.
- **Menu** : « Supprimer partout », « Libérer l'espace », « Récupérer à nouveau », « Refaire la synthèse avec <défaut> » (visible quand le VTT existe) et « Refaire la synthèse avec <l'autre> ». Disparaissent : tous les « Créer/Refaire VTT/MD », « Traiter avec Claude/Gemini » séparés et « Vérifier sur Drive » (remplacé par « Vérifier maintenant »).
- Les onglets Transcription et Synthèse sont inchangés. Le nom de fichier technique (`Note-….vtt`, `.md`) ne figure que dans la zone « Fichier » de la fiche.

### 2.3 Feuille « Comment ça marche » (première fois)

Feuille du bas, 3 étapes avec un pictogramme chacune (`ic_open` Chrome, `ic_cloud` attente, `ic_download` retour), s'affichant **avant** le premier lancement ; le parcours reprend à « Continuer » :

1. « Chrome s'ouvre avec le message déjà prêt (sinon, colle-le). »
2. « Envoie-le et laisse l'assistant travailler (quelques minutes). »
3. « Reviens dans Dictée : la transcription et la synthèse arrivent toutes seules. »

Case « Ne plus afficher » (cochée par défaut au premier affichage ; décochable). L'état `assistantHelpSeen` est persisté ; l'icône « ? » ouvre la même feuille sans bouton « Continuer », sans condition.

### 2.4 Liste des enregistrements

- **Badge** : « En attente de Claude » / « En attente de Gemini » ; pendant le parcours, l'étape en cours (« Envoi du MP3… »).
- **Glisser de droite à gauche** : même parcours que le bouton principal (récupération si besoin, envoi, Chrome). « Traitement en cours » si occupé ; « Déjà traité » si VTT et MD existent ; « En attente de Claude » si une attente est ouverte. Le geste reste désactivé en sélection.
- **Sélection multiple** : « Traiter (n) » remplace « VTT + MD ». Il récupère ce qui est sur le boîtier seulement, envoie les MP3 manquants sur Drive (MP3 seul, un seul lot), puis prépare **un seul message** (variante « lot », §3) qui liste les n fichiers, le copie, ouvre Chrome et met chaque enregistrement en attente. Exclus et signalés : enregistrements sans MP3 disponible, en erreur de récupération, avec attente ouverte, ou dont le VTT et le MD existent déjà.
- La barre d'avancement n'affiche plus « Transcription » ou « Synthèse » ; elle montre « Récupération » et « Envoi ».
- Au rafraîchissement : récupération automatique (§2.5).

### 2.5 Récupération automatique et notification

- À chaque `onForeground()` (retour de Chrome compris) et à chaque rafraîchissement, **si des attentes sont ouvertes** et que `drive.readonly` est déjà accordé, l'app lit le dossier Drive et copie les `<nom>.vtt` / `<nom>.md` absents. Elle n'ouvre jamais d'écran d'accord par elle-même : sans le droit, la carte dit « Autorise la lecture de Drive pour récupérer les résultats. » avec « Vérifier maintenant ».
- La règle « attente ouverte ou au moins un fichier local » du précédent document disparaît : **seules les attentes ouvertes** déclenchent la vérification. Libérer l'espace ne provoque donc aucun retéléchargement, et il n'y a plus de cas « fichier externe ».
- Quand le VTT **et** le MD d'une attente sont arrivés, une notification « Transcription et synthèse prêtes » (canal « Résultats des traitements », nom de l'enregistrement en texte secondaire) ouvre la fiche. Elle n'est pas postée si cette fiche est déjà à l'écran.
- Plusieurs enregistrements arrivés ensemble donnent une notification chacun (même `tag`, remplacée si rejouée).
- La récupération est vérifiée aussi à la demande par « Vérifier maintenant ». Pas de vérification en arrière-plan : l'app n'a plus de WorkManager ; l'attente se résout au prochain retour dans l'app.

### 2.6 Refaire la synthèse après un renommage

Après un renommage des locuteurs, le toast devient « Locuteurs renommés. » avec l'action **« Refaire la synthèse avec <défaut> »**. Elle relance le parcours avec la variante `synthese_seule` du modèle : l'assistant lit le VTT déjà sur Drive (envoyé avant si absent ou modifié : le VTT renommé a une nouvelle empreinte) et ne refait que le `.md`.

Comme un fichier local n'est jamais remplacé, cette demande porte un **instantané** (`assistantRequests.replaceMd` = identifiants + `md5Checksum` des `<nom>.md` présents sur Drive au lancement). La récupération n'accepte alors comme nouveau MD qu'un fichier Drive absent de cet instantané ; l'ancien MD local passe en `.old` par le mécanisme d'écriture existant. Deux nouveaux fichiers homonymes donnent un conflit signalé à l'utilisateur.

## 3. Modèles de message et variables

- Par assistant, trois variantes : **complet**, **synthèse seule**, **lot**. Six modèles au total, dans « Avancé », repliés. Un modèle égal à son défaut est stocké `null` (suit un futur défaut).
- Variables existantes inchangées (`{{fichier}}`, `{{nom}}`, `{{lien_drive}}`, `{{dossier}}`, `{{type}}`, `{{date}}`, `{{duree}}`, `{{synthese}}`). **Nouvelles :**
  - `{{glossaire}}` : le glossaire des réglages, une entrée par ligne. Une ligne du modèle qui ne contient que cette variable est **retirée** quand le glossaire est vide.
  - `{{liste_fichiers}}` et `{{nombre}}` (variante lot) : une ligne `- Note-….mp3 : <lien>` par enregistrement, et leur nombre. Dans cette variante `{{fichier}}`, `{{nom}}`, `{{lien_drive}}`, `{{type}}`, `{{date}}`, `{{duree}}` ne s'appliquent pas et sont signalées.
  - `{{vtt}}` (variante synthèse seule) : nom du fichier `<nom>.vtt` ; `{{lien_vtt}}` : son lien Drive.
- Remplacement toujours en une seule passe. La limite de 8 000 caractères d'adresse s'applique : le glossaire volumineux ou un lot long font omettre `?q=`, le message complet reste dans le presse-papiers et la feuille d'aide dit « sinon, colle-le ».
- Les défauts reprennent ceux de la version 0.13.0 ; le défaut complet ajoute une consigne « Utilise ce glossaire pour la transcription : … » et la variante synthèse seule saute les étapes de transcription.

## 4. Réglages : une rubrique « Traitement »

Remplace Transcription, Synthèse et Assistants (`SettingsPage.TREATMENT`). Chaque élément a sa phrase d'aide d'une ligne.

| Élément | Aide |
|---|---|
| Assistant par défaut : Claude / Gemini | « C'est lui que le bouton Traiter utilise. » |
| Prompt de synthèse (écran existant, avec ses variables) | « Dis à l'assistant comment écrire la synthèse. » |
| Glossaire (éditeur existant) | « Les noms et mots que l'assistant doit écrire correctement. » |
| Locuteurs (carnet des noms) | « Les noms proposés quand tu nommes un locuteur. » |
| Avancé (replié) : six modèles de message, variables insérables, « Rétablir » | « Le texte envoyé à l'assistant. Ne le change que si tu sais pourquoi. » |

L'avertissement de confidentialité du modèle actuel reste en tête de « Avancé ».

## 5. Migration d'état (`state.json`, version 11)

- `VERSION = 11`. La lecture d'une version ≤ 10 ne lit plus les champs supprimés ; elle n'en extrait que ce qui est conservé :
  - `synthesisSettings.prompt` → `synthesisPrompt` (`null` s'il vaut le défaut ou l'ancien défaut) ;
  - `transcriptionSettings.glossary` → `glossary` ;
  - `assistantTemplates` (v10) → le modèle « complet » de chaque assistant ; les deux autres variantes valent `null`.
- **Abandonnées** : les tâches de transcription ou de synthèse non terminées (`transcriptionTasks`), `automaticProcessingRequests`, `autoProcessAfterRecovery`, `synthesisProvenance`, `recordingSubjects`, `transcriptionAddressNeedsReview`, les erreurs `TRANSCRIBE`. Une ligne au journal, source APP, par tâche abandonnée : `Traitement par serveur supprimé : tâche abandonnée pour Note-….` ; le nom de l'enregistrement n'est pas un secret, aucun contenu n'est écrit.
- **Nouveaux champs** (valeurs par défaut) : `defaultAssistant = CLAUDE`, `assistantHelpSeen = false`, `synthesisPrompt`, `glossary`, `assistantRequests` gagne `replaceMd` (liste d'empreintes Drive, vide par défaut).
- **Effacement des clés** : à la première ouverture après migration, une fois `state.json` écrit en version 11, l'app supprime le fichier de préférences chiffrées `transcription-credentials`, ses homologues de synthèse et les entrées Android Keystore. L'opération est idempotente et se rejoue tant qu'elle n'a pas réussi.
- **Reste à nettoyer côté Android** : annulation du travail WorkManager périodique de transcription (sans quoi Android planifie une classe disparue), suppression du dossier privé de réponses de synthèse en attente, retrait de la dépendance. Ces opérations sont faites une seule fois, au même moment que l'effacement des clés.
- Les VTT et MD existants, les preuves d'envoi, le carnet des noms, les documents récupérés (`fetchedDocuments`), les attentes ouvertes et le choix d'envoi sont lus tels quels.
- Version 11 invalide : fichier mis de côté en `state.json.bad`, comme aujourd'hui. Pas de lecture descendante.

## 6. Textes

Règles : phrases courtes, deuxième personne, pas de jargon. « Transcription » et « synthèse » dans tous les boutons, badges, messages et réglages ; « VTT » et « MD » seulement dans la zone « Fichier » de la fiche et dans le journal. Je relis toutes les chaînes liées au traitement : `strings.xml`, `RecordingPipeline`, `AssistantStart`, `AssistantFetch.summary`, `SpeakerRenamePresentation`, `UnifiedDeletionPresentation` (« Est occupé… en traitement… »), `Journal`, Réglages. Les phrases changées sont listées dans le message du commit « textes et documentation ». La section « État » du README est réécrite.

## 7. Plan de commits (après validation)

1. **Suppression** : l'ancien circuit, ses tests, migration v11 (état seul, sans nouveau parcours). L'app compile ; la fiche n'a plus que « Récupérer » et « Envoyer » ; « Traiter avec… » reste branché sur l'ancien menu jusqu'au commit 2.
2. **Parcours** : `AssistantFlow`, carte, feuille d'aide, glissement, « Traiter (n) », « Refaire la synthèse », variantes de modèle.
3. **Récupération automatique et notification**.
4. **Réglages** : rubrique « Traitement », `{{glossaire}}`.
5. **Textes et documentation** : relecture des chaînes, `docs/specification.md`, README (« État », « Vie privée »), `versionName` 0.14.0 et `versionCode` 28.

Tests en JVM pure d'abord (rouges, puis verts) pour `AssistantFlow`, la nouvelle `AssistantTemplates` (variantes, `{{glossaire}}`, lot), `AssistantFetch` (instantané `replaceMd`), la migration v11 et la présentation de la carte. `./gradlew testDebugUnitTest` à chaque commit ; `lint` et `assembleDebug` aux commits 1, 4 et 5.

**Environnement :** le SDK Android 35 est installé dans cette session (`ANDROID_HOME=~/Android/Sdk`) ; les contrôles Gradle tournent ici.

## 8. Décisions à confirmer

Mes choix par défaut sont indiqués. Réponds « ok » pour tous, ou corrige ceux que tu veux changer.

1. **Sujets des enregistrements** (titre généré par le serveur après le VTT) : supprimés, la liste revient au titre « date + heure ». *Défaut : supprimés.* Autre option : garder les sujets déjà obtenus en lecture seule.
2. **Provenance de la synthèse** (modèle, correspondance au VTT, badge « Ancien VTT ») : supprimée avec le serveur. La fiche garde « Claude (Drive) / Gemini (Drive) » issu de `fetchedDocuments`. Après un renommage, c'est le toast « Refaire la synthèse » qui remplace le badge « Ancien VTT ». *Défaut : supprimée.*
3. **Récupération en arrière-plan** : aucune (WorkManager disparaît). L'attente se règle au retour dans l'app. *Défaut : aucune.* Autre option : une vérification périodique sans écran, avec notification même app fermée (ajoute WorkManager, `drive.readonly` sans écran d'accord, ~15 minutes).
4. **Lot** : les enregistrements du lot encore sur le boîtier sont récupérés d'abord (ton texte parlait seulement d'envoyer les MP3 manquants). *Défaut : récupérés d'abord.*
5. **Six modèles dans « Avancé »** (trois variantes × deux assistants). *Défaut : oui.* Autre option : un seul modèle par assistant, avec la variante « synthèse seule » et la variante « lot » dérivées par un en-tête fixe non modifiable.
6. **Version** : `versionName` 0.14.0 et `versionCode` 28 dans le dernier commit. *Défaut : oui.*
7. **Branche** : je travaille sur `claude/keen-goldberg-kakezv` (seule branche poussable ici), avec une pull request en brouillon.

## 9. Décisions validées

Le document a été validé avec deux changements aux choix par défaut ci-dessus ; les décisions 2, 4, 5, 6 et 7 sont acceptées telles quelles, et le remplacement du MD (nouveau fichier sur Drive seulement, ancien MD gardé en `.old` sur le téléphone) aussi.

- **Décision 1, sujets : conservés.** Les modèles de message (complet et lot) ajoutent la consigne « Commence le MD par une ligne `# <titre court de 3 à 8 mots>` ». L'application prend ce titre comme sujet de l'enregistrement, dans la liste et dans la fiche, et revient au titre « date + heure » s'il n'y en a pas. L'extraction du titre s'écrit test d'abord (`RecordingSubject`). Le champ `recordingSubjects` reste dans l'état.
- **Décision 3, arrière-plan : WorkManager conservé pour les seuls fichiers des assistants.** Travail périodique (intervalle minimal de 15 minutes, réseau requis), programmé seulement tant qu'il existe au moins une attente ouverte, arrêté quand il n'y en a plus ou 2 h après la dernière attente. La notification « Transcription et synthèse prêtes » est envoyée par ce travail. Tout autre usage de WorkManager lié à l'ancien serveur est supprimé ; au premier démarrage, le travail périodique de l'ancien serveur est annulé par sa balise (`LegacyCleanup`).

