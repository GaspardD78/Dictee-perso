# Traitement manuel par assistant (Claude, Gemini) : conception

Statut : **à valider par Geoff avant tout code.** Aucune ligne de production n'est écrite tant que ce document n'est pas approuvé.

## 1. Objectif et périmètre

Ajouter, à côté du traitement par serveur (transcription + synthèse), qui reste inchangé, un traitement lancé à la main : l'utilisateur ouvre Claude ou Gemini dans Chrome avec un message prérempli. L'assistant lit le MP3 sur Drive et dépose `<nom>.vtt` et `<nom>.md` dans le même dossier Drive. L'appli les récupère ensuite.

Hors périmètre : sélection multiple, traitement automatique, applis Claude et Gemini, tout changement du pipeline serveur.

Ce que l'appli fait : construire le message, le copier, ouvrir Chrome, suivre l'attente, récupérer les fichiers, valider le VTT.
Ce que l'appli ne fait pas et ne peut pas vérifier : que l'assistant sache lire le MP3, transcrire et écrire dans Drive (voir §9, risques).

## 2. Parcours écran par écran

### 2.1 Fiche d'un enregistrement

Menu de la fiche (après « Refaire le VTT et le MD » / « Refaire le MD ») :

- « Traiter avec Claude » et « Traiter avec Gemini ».
- Actifs si le MP3 est sur le téléphone ou sur Drive. Grisés, avec raison, si une transcription ou une synthèse serveur est active sur l'enregistrement ou si une attente d'assistant est déjà ouverte (une seule à la fois par enregistrement ; il faut l'annuler d'abord).
- « Vérifier sur Drive » : visible quand Drive est activé. Lance la récupération (§5) pour cet enregistrement. Actif même sans attente ouverte.

Carte du parcours : quand le VTT ou le MD manque, elle propose deux boutons secondaires « Traiter avec Claude » / « Traiter avec Gemini », sous l'unique action principale existante (qui reste l'action serveur). Les onglets n'ont aucune action, comme aujourd'hui.

Clic sur « Traiter avec X » :

1. **Prérequis Drive.** Le MP3 doit figurer dans la liste Drive du dossier de la destination courante (compte + dossier choisi). Les MP3 n'ont pas de preuve d'envoi dans `state.json` (seuls les VTT et MD en ont, `SendJob.kt`) : la « preuve » est donc l'entrée `<Type>-<nom>.mp3` (ou l'ancien `<nom>.mp3`) de la liste Drive de ce dossier, avec son identifiant. Sans elle : la fenêtre d'envoi existante (`DriveSendDialog`) s'ouvre avec le choix « MP3 + VTT + MD » présélectionné et limitée à cet enregistrement ; à la confirmation et à la fin de l'envoi, l'action reprend d'elle-même (mécanisme `onConfirmed` de `DriveSendRequests`). Annuler ne change rien.
2. **Message** construit depuis le modèle de l'assistant (§3) avec les variables remplacées.
3. **Presse-papiers** : `ClipboardManager.setPrimaryClip`, description marquée `ClipDescription.EXTRA_IS_SENSITIVE` (API 33+ ; ignoré sans effet en dessous, minSdk 31).
4. **Chrome** : Intent `ACTION_VIEW` + `setPackage("com.android.chrome")` (§4).
5. **Toast** : « Message copié. S'il n'apparaît pas dans le champ, colle-le. »
6. **Attente** : une attente est enregistrée (§6) ; le badge passe à « En attente de Claude » / « En attente de Gemini ».
7. **Journal** : une ligne en source `ASSISTANT` (affichée « Assistant ») : `Claude : Note-20260101120000.mp3` (assistant + nom de fichier). Jamais le contenu du message, ni l'URL, ni le lien Drive.

Pendant l'attente : la fiche affiche « En attente de Claude depuis 14:32 » avec « Vérifier sur Drive » et « Annuler l'attente ». L'attente n'est pas une tâche de la file : elle ne bloque ni le serveur, ni une récupération, ni un envoi, ni une suppression. Une suppression de l'enregistrement la supprime aussi.

Fin de l'attente : dès que le VTT **et** le MD sont sur le téléphone, ou sur « Annuler ». Si un seul des deux est arrivé, l'attente continue pour l'autre.

### 2.2 Liste des enregistrements

- Le badge de ligne affiche « En attente de Claude » / « En attente de Gemini » (rang d'affichage entre « Transcription » et « Sur Drive » dans la table des états, ne prime jamais sur Erreur, Récupération, Envoi ni Transcription).
- Le geste « glisser vers la gauche » et les actions collectives ne changent pas : ils ne déclenchent jamais l'assistant (pas de sélection multiple).
- Le rafraîchissement (tirer vers le bas, ouverture) exécute la récupération §5.

### 2.3 Réglages > « Assistants » (nouvelle rubrique)

Sous-écran ajouté à `SettingsPage` (HOME, BOX, STORAGE, TRANSCRIPTION, SYNTHESIS, **ASSISTANTS**), même mécanique que « Prompt et format » de la synthèse (`PromptScreen`) :

- Deux modèles modifiables : « Modèle pour Claude », « Modèle pour Gemini ».
- Insertion des variables par puces : `{{fichier}}`, `{{nom}}`, `{{lien_drive}}`, `{{dossier}}`, `{{type}}`, `{{date}}`, `{{duree}}`, `{{synthese}}`.
- « Enregistrer » et « Rétablir le modèle par défaut » par modèle.
- Avertissement fixe : « Le message contient le nom du fichier, le nom du dossier Drive et le lien du MP3. L'audio est traité par Anthropic (Claude) ou par Google (Gemini) selon le bouton. »
- Un modèle vide est refusé (« Le modèle ne peut pas être vide. »). Une variable inconnue (`{{foo}}`) est laissée telle quelle et signalée à l'enregistrement, sans bloquer.

### 2.4 Dossier Drive / Journal

- Journal : nouvelle source `ASSISTANT`, nouveau filtre « Assistant ».
- Dossier Drive : inchangé.

## 3. Modèles et variables

### 3.1 Variables

| Variable | Valeur |
|---|---|
| `{{fichier}}` | `RecordName.fileName(type, nom, MP3)`, p. ex. `Note-20260101120000.mp3` |
| `{{nom}}` | `Note-20260101120000` (nom de fichier sans extension) |
| `{{lien_drive}}` | `https://drive.google.com/file/d/<id>/view`, `<id>` pris dans l'entrée Drive du MP3 |
| `{{dossier}}` | nom du dossier Drive de la destination (`KnownFolder.name`) |
| `{{type}}`, `{{date}}`, `{{duree}}` | mêmes valeurs que `SynthesisPrompt.variables` (Type, `dd/MM/uuuu HH:mm`, durée, « Non disponible » si taille inconnue) |
| `{{synthese}}` | prompt de synthèse des réglages, **déjà rendu** avec `SynthesisPrompt.render` |

Remplacement en **une seule passe** (une regex sur les huit noms), donc une valeur qui contient `{{...}}` n'est jamais re-substituée. Le prompt de synthèse est rendu avant d'être inséré ; comme il n'y a pas encore de VTT, `{{intervenants}}` y vaut « Non disponible ».

Deux remarques sur le modèle par défaut demandé :
- Le prompt de synthèse par défaut finit déjà par « Type : … Date : … Durée : … Intervenants : … ». Le modèle ajoute juste après « Type : … · Date : … · Durée : … » : les informations sont dupliquées. Je les laisse comme demandé ; à toi de dire si on retire la ligne du modèle.
- Taille du message par défaut, mesurée sur une fixture synthétique : ≈ 1 750 caractères, ≈ 2 700 après encodage URL. Il reste donc ≈ 5 000 caractères de marge avant la limite de 8 000.

### 3.2 Modèles par défaut

Ceux de la demande, mot pour mot. Claude : étapes 1 à 6 (connecteur Drive, faster-whisper, speechbrain, VTT strict, MD, dépôt sans conversion). Gemini : même structure, les étapes 1 à 3 remplacées par « Écoute le fichier audio {{lien_drive}} et transcris-le fidèlement en distinguant les locuteurs », étapes suivantes renumérotées 2 à 4. Constantes `DEFAULT_CLAUDE_TEMPLATE` / `DEFAULT_GEMINI_TEMPLATE` dans un nouveau `AssistantTemplates.kt`, sans dépendance Android.

### 3.3 Stockage des modèles

Dans `state.json` (§7). Un modèle égal au défaut est stocké `null` : il suit alors un futur défaut modifié (même principe que l'ancien prompt de synthèse). « Rétablir » remet `null`.

## 4. URL et Intent Chrome

### 4.1 Construction (Kotlin pur, `AssistantLaunch.kt`)

- Claude : `https://claude.ai/new?q=<message>`
- Gemini : `https://gemini.google.com/app?q=<message>`
- Encodage : pourcentage sur les octets UTF-8, seuls `A-Z a-z 0-9 - . _ ~` restent littéraux ; l'espace donne `%20` (pas `+`), le saut de ligne `%0A`. Pas de `URLEncoder` (il donne `+` et dépend d'un jeu de caractères par défaut) ni `android.net.Uri` (testable sans Android).
- Limite : si la **longueur totale de l'URL** (préfixe compris) dépasse **8 000 caractères**, l'URL est ouverte sans `?q=` (`https://claude.ai/new`). Le presse-papiers reçoit toujours le message complet. Le toast reste identique ; il est le seul recours dans ce cas, ce que l'utilisateur voit puisque le champ est vide.
- La longueur se compte sur l'URL encodée, pas sur le message brut.

### 4.2 Intent

```kotlin
Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.android.chrome").addFlags(FLAG_ACTIVITY_NEW_TASK)
```

`startActivity` dans un `try` ; sur `ActivityNotFoundException` (Chrome absent ou désactivé), même Intent sans `setPackage` : navigateur par défaut. Pas de `<queries>` dans le manifeste : on ne teste pas la présence, on essaie. Si le second essai échoue aussi, toast « Aucun navigateur disponible. » et le message reste dans le presse-papiers.

### 4.3 Confidentialité

L'URL contient le message, donc le nom de fichier, le nom du dossier et le lien Drive : elle entre dans l'historique de Chrome et dans les journaux des services visés. L'audio n'est jamais envoyé par l'appli. Le journal de l'appli ne contient ni message ni URL. Le README (« Vie privée ») le dira.

## 5. Récupération du VTT et du MD

### 5.1 Quand

- Bouton « Vérifier sur Drive » (un enregistrement).
- Rafraîchissement normal : après la lecture de la liste Drive, pour chaque enregistrement éligible.

**Règle d'éligibilité au rafraîchissement** (à valider, voir §10) : un enregistrement est traité s'il a une attente ouverte, ou s'il a déjà au moins un fichier sur le téléphone. Raison : « Libérer l'espace » supprime tous les fichiers du téléphone d'un enregistrement (`PhoneDeletion.execute`) ; sans cette règle, le rafraîchissement suivant retéléchargerait aussitôt VTT et MD. Le bouton « Vérifier sur Drive » n'a pas cette restriction.

### 5.2 Choix des fichiers (Kotlin pur, `AssistantFetch.kt`, testé d'abord)

`AssistantFetch.plan(recording, remote, phoneNames, known)` renvoie une liste d'actions par type (VTT, MD) :

- `Download(fileId, name)` : exactement une entrée Drive nommée `<Type>-<nom>.vtt` / `.md` (nom exact, via `RecordName.parse`), fichier non vide, **absent du téléphone**.
- `SkipLocal` : un fichier local de ce type existe, quel qu'il soit. **On ne remplace jamais un fichier local.**
- `Conflict` : plusieurs entrées homonymes (même règle que `DriveWriteAction.CONFLICT`) → journal, rien téléchargé.
- `Unsupported` : l'entrée est un Google Doc converti (`application/vnd.google-apps.*`), non téléchargeable en `alt=media` → journal + raison sur la fiche.
- `Unchanged` : même `driveFileId` + même `md5Checksum` qu'une tentative précédente invalide (§5.4) → on ne retente pas.

Prérequis de listage : `DriveFile` gagne `mimeType` et `md5Checksum` (optionnels, `listEntries` les demande dans `fields`).

### 5.3 Téléchargement et écriture

- `DriveClient.download(fileId, maxBytes): ByteArray` : `GET /files/{id}?alt=media`, même `send` (jeton, un seul réessai sur 401). Plafond 5 Mo (VTT) et 1 Mo (MD) ; au-delà : erreur « Fichier trop volumineux ».
- Écriture dans le dossier du téléphone via `PhoneStore.writeGuarded(..., replace = false, ...)` : passage par `.part`, `.old` si besoin, jamais de remplacement. Si un fichier apparaît entre-temps, l'écriture est refusée et rien n'est remplacé.
- VTT : contrôle `WebVtt.parse` (UTF-8, en-tête, horodatages), le même qui valide le VTT serveur. Invalide → **non écrit**, ligne d'erreur au journal (`erreur : Assistant : VTT invalide (<raison>)`, sans contenu), raison sur la fiche (§5.4). **Le MD est quand même récupéré.**
- MD : écrit tel quel. Aucun contrôle de contenu au-delà de l'UTF-8 valide.
- Après écriture : relecture du dossier (comme après chaque promotion). Une preuve d'envoi `DriveReceipt(destination, nom, driveFileId, sha256)` est enregistrée pour chaque fichier téléchargé, afin qu'il ne soit pas proposé ensuite dans « Envoyer (N) » : sans elle, l'appli tenterait de remplacer le fichier de l'assistant par une copie identique. Cette preuve ne vaut que pour l'option (a), où l'appli voit le fichier dans la liste Drive ; avec (b) ou (c), le fichier n'est pas dans la liste (ou n'est pas modifiable par l'appli) et seul `fetchedDocuments` garde sa trace.
- Aucune synthèse ni transcription serveur n'est déclenchée par l'arrivée des fichiers.

### 5.4 Raison affichée sur la fiche

Nouveau champ d'état `assistantIssues` (§7) : un enregistrement → `driveFileId`, `md5Checksum`, raison. Affichée dans la carte du parcours à l'étape VTT (« Le VTT de l'assistant est invalide : en-tête WEBVTT absent. Il n'a pas été copié sur le téléphone. »). Effacée quand un VTT valide est écrit, ou quand le fichier Drive change (md5 différent → nouvelle tentative), ou à l'annulation.

### 5.5 Provenance

Pour chaque fichier téléchargé, un enregistrement `FetchedDocument(fileName, driveFileId, sha256, origin)` où `origin` ∈ {CLAUDE, GEMINI, EXTERNAL}. `origin` = assistant de l'attente ouverte au moment du téléchargement, sinon EXTERNAL. Affichage :

- « Claude (Drive) », « Gemini (Drive) », ou « Assistant externe », là où la fiche affiche aujourd'hui le modèle (ligne de provenance de l'onglet Synthèse, et sous le VTT).
- Valable tant que le SHA-256 du fichier local est celui enregistré. Un fichier modifié ensuite (p. ex. VTT renommé par le nommage des locuteurs) n'a plus de provenance affichée comme assistant : la fiche revient au libellé actuel « inconnu », conformément au principe existant (« un MD modifié ou importé a une provenance inconnue »).
- La provenance d'un MD assistant ne touche pas `SynthesisProvenance` (réservée au serveur : modèle + correspondance au VTT). Un MD assistant s'affiche sans modèle, avec « Claude (Drive) » à la place.

### 5.6 Comment l'appli voit les fichiers de l'assistant : options à choisir

Constat : avec `drive.file`, l'appli ne voit que les fichiers qu'elle a créés ou que l'utilisateur lui a ouverts. Les `.vtt` et `.md` créés par Claude ou Gemini sont invisibles pour elle, même dans « son » dossier. Il faut choisir l'une de ces voies avant d'écrire la récupération. (Les affirmations sur la vérification Google viennent de ma connaissance des règles Google, non vérifiées ici faute d'accès réseau au site ; à contrôler avant décision.)

| | (a) Ajouter `drive.readonly` | (b) Google Picker, fichier par fichier | (c) Sans nouveau droit Google |
|---|---|---|---|
| Principe | Lecture de tout le Drive ; `listEntries` voit alors les fichiers de l'assistant, `alt=media` les télécharge. L'envoi reste en `drive.file`. | Pour chaque fichier, l'utilisateur ouvre le sélecteur Google et choisit `<nom>.vtt` puis `<nom>.md`. Google accorde l'accès à ces fichiers à l'appli, qui les télécharge. | (c1) Sélecteur Android `ACTION_OPEN_DOCUMENT` sur le fournisseur de l'appli Drive, sans API ni droit. (c2) Cible de partage Android : « Partager » depuis Drive ou Chrome vers Dictée. (c3) Coller le VTT / MD copié depuis la réponse de l'assistant. (c4) Télécharger les fichiers à la main dans le dossier du téléphone, déjà reconnus. |
| Écran de consentement OAuth | Nouvelle ligne « Consulter et télécharger tous vos fichiers Google Drive », droit **restreint** : avertissement fort. Nouveau consentement pour les installations existantes. | Inchangé (`drive.file`). | Inchangé ou sans objet. |
| Vérification Google | Droit restreint : vérification de l'app et, pour une diffusion publique, évaluation de sécurité annuelle par un tiers. En mode « Testing » (utilisateurs de test, jetons de 7 jours, déjà le cas aujourd'hui) pas de vérification. | Aucune supplémentaire (`drive.file` n'est pas sensible, d'après le README). Réserve : l'API Picker doit être activée, déjà le cas pour « Autre dossier… ». | Aucune. |
| Expérience | **Automatique** : « Vérifier sur Drive » et le rafraîchissement suffisent. Aucune action sur le téléphone. | Manuelle : 2 sélections dans le sélecteur par enregistrement (VTT puis MD, ou 2 fichiers d'un coup si le sélecteur le permet). Pas de récupération au rafraîchissement. | (c1) manuelle comme (b), sans Google Cloud. (c2) manuelle, depuis une autre appli. (c3) manuelle, sans Drive du tout. (c4) 100 % manuelle, zéro code. |
| Vie privée | **L'appli peut lire tout le Drive.** Le README, qui vante `drive.file`, doit être réécrit. Les droits du jeton dépassent le besoin. | Accès limité aux fichiers choisis. | Minimale. |
| Code | `SCOPE_READONLY`, requête à deux droits, `alt=media`, champs `mimeType`/`md5Checksum`. Le plus simple. | `GoogleAuth.picker()` à étendre à la sélection de fichiers (je n'ai pas pu vérifier que `play-services-auth:22.0.0` expose un `ResourceParameter` pour les fichiers : seul `PICKER_ALLOW_FOLDER_SELECTION` est utilisé aujourd'hui). Si ce n'est pas possible, (b) tombe et il reste (c1). | (c1) un `ActivityResultContracts.OpenMultipleDocuments` ; (c2) un filtre d'Intent ; (c3) un champ de saisie. |
| Risques | Refus de la vérification si diffusion publique. Jeton de 7 jours en test. | Sélecteur lourd sur téléphone ; l'utilisateur peut choisir le mauvais fichier (contrôle du nom et du VTT à l'arrivée). | (c1) : le fournisseur Drive n'expose peut-être pas les dossiers ni les fichiers créés par un tiers de la même façon : à tester sur le téléphone. Aucune détection automatique d'arrivée. |

Les options écartées : `drive.metadata.readonly` (liste mais ne télécharge pas) ; fichiers « placeholders » créés par l'appli pour que l'assistant les remplisse (l'assistant ne peut généralement pas modifier un fichier qu'il n'a pas créé, d'après les limites que le connecteur Drive documente pour lui-même ; non vérifié pour Claude.ai ni Gemini).

**Ma recommandation, à toi de trancher :** pour un usage personnel avec l'écran de consentement en « Testing » et toi comme utilisateur de test, **(a)** donne seul l'expérience que tu décris (récupération au rafraîchissement, aucune action). Son coût est le droit de lecture sur tout ton Drive et un README à corriger. Si tu veux garder `drive.file` seul, la meilleure voie est **(c1) avec (c3) en secours**, à tester d'abord sur ton téléphone ; (b) ne devient intéressant que si le sélecteur sait choisir des fichiers (à vérifier).

Le code de §5.3 et §5.4 ne dépend pas du choix : seule la source des octets change (`DriveClient.download` pour (a) et (b), un `InputStream` pour (c)). `AssistantFetch.plan` reste le même pour (a) ; pour (b) et (c), il est remplacé par « les fichiers choisis par l'utilisateur » avec le même contrôle de nom et de VTT.

## 6. Attente d'assistant (pas une tâche de la file)

- Représentée dans `state.json` par `assistantRequests` (§7), **pas** dans `transcriptionTasks`, qui est la file serveur. Elle ne passe pas par `TranscriptionCoordinator`, ne tient aucun verrou, n'apparaît pas dans le rang de file ni dans la barre d'avancement, et ne démarre pas le service de premier plan.
- Calcul d'affichage : nouvelle entrée de `DisplayState` (`WaitingAssistant(assistant)`), libellé « En attente de Claude » / « En attente de Gemini », évaluée après `Sending` et `Transcription` ; `RecordingPipeline` ajoute le libellé à l'étape VTT (et MD) comme `WAITING` avec raison « Le traitement se fait dans Chrome. ».
- Annulation : « Annuler l'attente » sur la fiche, immédiate, sans confirmation (rien n'est perdu : ni message, ni fichier). Elle n'arrête évidemment pas l'assistant dans Chrome.
- Pas de délai d'expiration automatique : l'attente reste jusqu'aux deux fichiers ou à l'annulation. Une attente dont l'enregistrement a disparu (plus aucune source) est purgée au chargement.

## 7. Schéma d'état et migration (`state.json`, version 10)

`LocalState` gagne (tous avec valeur par défaut vide) :

```kotlin
enum class Assistant { CLAUDE, GEMINI }
enum class DocumentOrigin { CLAUDE, GEMINI, EXTERNAL }

data class AssistantTemplates(val claude: String? = null, val gemini: String? = null)  // null = modèle par défaut
data class AssistantRequest(val recordingName: String, val assistant: Assistant, val requestedAtMillis: Long)
data class FetchedDocument(val fileName: String, val driveFileId: String, val sha256: String, val origin: DocumentOrigin)
data class AssistantIssue(val recordingName: String, val driveFileId: String, val md5Checksum: String?, val reason: String)

LocalState(
    …,
    val assistantTemplates: AssistantTemplates = AssistantTemplates(),
    val assistantRequests: List<AssistantRequest> = emptyList(),   // au plus une par enregistrement
    val fetchedDocuments: List<FetchedDocument> = emptyList(),
    val assistantIssues: List<AssistantIssue> = emptyList(),
)
```

JSON : `assistantTemplates` `{"claude": "…"|null, "gemini": "…"|null}`, `assistantRequests`, `fetchedDocuments`, `assistantIssues` : tableaux d'objets. `VERSION = 10`.

**Migration** (`LocalStateStore.read`, même schéma que les versions 5 à 9) : pour `version < 10`, les quatre champs valent leurs valeurs par défaut ; rien d'autre ne change. Pour `version >= 10`, lecture stricte : un nom d'assistant ou d'origine inconnu lève `JSONException` (comme `driveSendChoice` aujourd'hui) et le fichier est mis de côté en `state.json.bad`. Écriture : toujours en version 10. Une version 10 relue par une appli plus ancienne n'est pas prise en charge (le code actuel n'a pas de lecture descendante non plus).

Autres effets :
- La purge d'un enregistrement (suppression unifiée, `PhoneDeletion`) retire aussi ses `assistantRequests` et `assistantIssues`. Les `fetchedDocuments` ne sont retirés que quand le fichier local disparaît (comparaison de nom au chargement).
- `Source` gagne `ASSISTANT`, avec le filtre correspondant dans l'écran Journal ; `LINE_FORMAT` (`[A-Z]+`) l'accepte déjà.

## 8. Tests (d'abord, rouges, puis le code)

Tous en JVM pure, fixtures synthétiques (noms `Note-20260101120000`, identifiants Drive factices `fileA`, `fileB`), dans `app/src/test/java/top/supergeoff/dictee/` :

**`AssistantTemplatesTest`**
- le modèle Claude par défaut contient `{{fichier}}`, `{{nom}}`, `{{lien_drive}}`, `{{dossier}}`, `{{synthese}}` ; le modèle Gemini remplace les étapes 1 à 3 par l'écoute du lien ;
- remplacement de chacune des huit variables ;
- remplacement en une passe : une valeur contenant `{{nom}}` n'est pas re-substituée ;
- `{{synthese}}` est rendu avec `SynthesisPrompt.render` (type, date, durée remplacés, intervenants « Non disponible ») avant insertion ;
- variable inconnue laissée telle quelle et signalée ; modèle vide refusé ;
- `{{lien_drive}}` utilise l'identifiant de l'entrée Drive ; absent → erreur de prérequis ;
- stockage `null` quand le modèle est égal au défaut ; rétablissement.

**`AssistantLaunchTest`**
- URL Claude et Gemini exactes pour un message d'exemple ;
- encodage UTF-8 (`é`, `«`, `…`, `·`, `<v A>`), espace en `%20`, saut de ligne en `%0A`, `&`, `?`, `#`, `=` encodés ;
- aucune `+` dans la partie `q` ;
- limite : URL de 8 000 caractères exactement acceptée avec `?q=`, 8 001 refusée → URL sans `?q=` ; la longueur compte le préfixe ;
- le message par défaut avec le prompt par défaut reste sous la limite (garde-fou de régression) ;
- le journal construit `Claude : Note-….mp3` et ne contient ni message ni URL.

**`LocalStateTest` (complété)**
- lecture d'un `state.json` version 9 (fixture existante) → champs assistant vides, reste identique ;
- aller-retour version 10 avec modèles, attente, documents récupérés, problème ;
- nom d'assistant inconnu → `JSONException` / `state.json.bad` ;
- `VERSION == 10`.

**`AssistantFetchTest`**
- VTT et MD présents sur Drive et absents du téléphone → deux `Download` ;
- fichier local déjà présent → `SkipLocal`, jamais de remplacement ;
- seul le VTT présent localement → seul le MD est téléchargé ;
- deux entrées homonymes → `Conflict` ;
- Google Doc converti → `Unsupported` ;
- fichier de taille zéro ignoré ;
- nom d'un autre enregistrement ou d'un autre type ignoré ;
- même `driveFileId` + `md5Checksum` qu'un problème enregistré → `Unchanged` ;
- règle d'éligibilité du rafraîchissement : attente ouverte ou fichier local existant ; un enregistrement vidé par « Libérer l'espace » (aucun fichier local, aucune attente) n'est pas retraité.

**`AssistantFetchFlowTest`** (faux `PhoneStore`, faux `Http`, comme `SendJobTest`)
- VTT invalide → non écrit, ligne d'erreur au journal, problème enregistré, **MD quand même écrit** ;
- écriture par `.part` puis `.old`, jamais de remplacement d'un fichier existant apparu entre-temps ;
- preuve d'envoi enregistrée pour chaque fichier téléchargé ;
- provenance : attente Claude → `CLAUDE` ; sans attente → `EXTERNAL` ; fichier modifié ensuite → provenance non affichée ;
- 401 : un seul réessai ;
- l'attente se clôt quand VTT et MD sont tous deux présents, pas avant.

**`RecordingPipelineTest` / `RecordingStateTest` (complétés)**
- badge « En attente de Claude » / « En attente de Gemini » ; priorité derrière Erreur, Récupération, Envoi, Transcription ;
- boutons secondaires présents quand le VTT ou le MD manque, absents sinon ;
- boutons grisés pendant une tâche serveur ou une attente déjà ouverte ;
- l'attente n'est pas comptée dans le rang de file.

**`AssistantPrerequisiteTest`**
- MP3 absent de la liste Drive de la destination courante → action « Envoyer le MP3 sur Drive » d'abord, puis reprise ;
- MP3 présent dans un autre dossier ou pour un autre compte → prérequis non rempli ;
- ancien nom `<nom>.mp3` accepté.

Contrôles de fin d'étape : `./gradlew testDebugUnitTest`, `./gradlew lint`, `./gradlew assembleDebug`. Je ne peux pas les lancer tant que le SDK Android 35 n'est pas installé dans cet environnement ; je le vérifierai au démarrage du lot 1 et je te le dirai si ce n'est pas possible.

Sur téléphone (hors tests, à faire par toi) : l'ouverture dans Chrome, la prise en compte de `?q=` par claude.ai et gemini.google.com, le marquage « sensible » du presse-papiers, la récupération depuis le vrai Drive.

## 9. Risques hors appli à valider avant de coder

- **Gemini et `?q=`.** Je n'ai pas pu vérifier que `https://gemini.google.com/app?q=` préremplit le champ (je sais que `claude.ai/new?q=` le fait). Le toast prévoit déjà le cas contraire ; si Gemini ne préremplit pas, le bouton devient « copier et ouvrir ».
- **Gemini peut-il lire un MP3 de Drive et écrire dans Drive ?** À ma connaissance, Gemini dans le navigateur lit des fichiers Drive joints mais n'écrit pas de fichiers `.vtt` / `.md` dans un dossier choisi sans extension adaptée. Test manuel d'abord avec un MP3 fictif.
- **Claude : lecture du MP3 et exécution de faster-whisper.** Le connecteur Drive de Claude.ai lit des documents ; un MP3 binaire dans l'espace de travail de l'exécution de code, puis `faster-whisper`/`speechbrain` (téléchargement de modèles, CPU seul, durée d'un enregistrement de 30 minutes) sont des hypothèses du modèle de message que l'appli ne contrôle pas. À tester à la main sur une courte fixture avant d'investir dans l'interface.
- **Nom des fichiers déposés.** Le message impose `{{nom}}.vtt` / `{{nom}}.md` (soit `Note-AAAAMMJJHHMMSS.vtt`). Si l'assistant dépose un autre nom, rien n'est récupéré : la fiche l'indique dans l'attente (« Aucun fichier `<nom>.vtt` trouvé »).

## 10. Questions ouvertes (réponse attendue avec ta validation)

1. **Option du §5.6 :** (a), (b), (c1) + (c3) ou une autre ?
2. **Règle de récupération au rafraîchissement :** « attente ouverte ou au moins un fichier local » (ma proposition, évite de retélécharger après « Libérer l'espace »), ou tous les enregistrements ?
3. **Branche.** Tu demandes `feature/traitement-assistant`. Cette session ne peut pousser que sur `claude/exciting-shannon-5aw9zx` (la branche de la PR du dépôt). Je travaille donc sur cette branche, sauf si tu m'autorises à pousser `feature/traitement-assistant`.
4. **Doublon Type/Date/Durée** dans le modèle par défaut (§3.1) : on garde ou on retire ?
5. **Version.** Ce travail passe l'état à la version 10. Dois-je aussi monter `versionName` / `versionCode` (comme le plan DIC-21 l'avait fait) ou laisser cela à la publication ?

## 11. Plan de commits (après validation)

1. Modèles et migration d'état (`AssistantTemplates.kt`, `LocalState` v10, tests rouges puis verts).
2. Boutons et Intent (`AssistantLaunch.kt`, prérequis Drive, attente, journal, tests).
3. Récupération Drive (`AssistantFetch.kt`, `DriveClient.download`, provenance, tests).
4. Interface (menu de la fiche, carte du parcours, badge, rubrique « Assistants », filtre Journal).
5. Documentation (`docs/specification.md` : Fiche, Réglages, Drive, Journal, État local ; `README.md` : « Vie privée » et, selon le choix du §5.6, « Google Drive pour qui compile »).

`./gradlew testDebugUnitTest` à la fin de chaque étape ; `lint` et `assembleDebug` aux étapes 4 et 5.
