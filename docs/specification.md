# Dictée : spécification du produit

Statut : ce document décrit la version 0.16.1. Les assistants Claude et Gemini remplacent entièrement l'ancien circuit de transcription et de synthèse par serveur. La recette sur appareil, la vérification Drive réelle et celle de l'APK signé restent à faire, ainsi que la recette matérielle des réglages du boîtier.

Le protocole Bluetooth du MECHEN V05 est décrit dans [`protocole-v05.md`](protocole-v05.md).

## Objectif

Dictée récupère les enregistrements du MECHEN V05 par Bluetooth et les range dans un dossier du téléphone choisi par l'utilisateur. Elle peut ensuite envoyer dans un dossier Google Drive les fichiers qui n'y sont pas encore. La suppression sur le boîtier exige une demande explicite ; la récupération ne supprime jamais automatiquement les enregistrements.

## Décisions

| Sujet | Décision | Raison |
|---|---|---|
| Organisation des écrans | Une liste centrale, une fiche par enregistrement et une page Réglages | Un enregistrement n'apparaît qu'à un endroit, avec un seul état lisible d'un coup d'œil. |
| Accès à Drive | Le droit de base reste `drive.file`. Le droit complet `drive` est demandé en autorisation incrémentale, au premier « Traiter avec… » ou « Vérifier maintenant » pour relire les VTT et MD déposés par l'assistant, ou à l'envoi d'un de ces fichiers retouché sur le téléphone. `drive.readonly` n'est plus demandé. | `drive.file` ne voit ni ne modifie les fichiers créés par un assistant : limite levée par `drive`. `drive` est un droit restreint, comme l'était `drive.readonly` : l'écran de consentement se publie « In production » sans vérification (usage personnel, moins de 100 utilisateurs), sinon l'autorisation expire au bout de sept jours en mode test. Le droit est à déclarer dans Google Cloud > Écran de consentement > Accès aux données. L'app ne lit et n'écrit que dans le dossier choisi. |
| Traitement | Un seul circuit : « Traiter avec <assistant> » enchaîne la récupération du MP3, son envoi sur Drive, la copie du message et l'ouverture de Chrome. L'assistant lit le MP3 dans Drive et y dépose `<nom>.vtt` et `<nom>.md` ; l'app les récupère seule. Il n'y a plus de serveur de transcription ni de synthèse. | Aucune clé d'API ni file de tâches : un geste explicite par traitement, un seul parcours à comprendre. |
| Stockage sur le téléphone | Dossier choisi avec le sélecteur de dossiers d'Android (Storage Access Framework), avec une permission persistante | C'est la seule façon d'écrire des fichiers dans un dossier visible par l'utilisateur et de les relire après une réinstallation de l'app. |
| Noms de fichiers | `<Type>-<nom>.<extension>`, avec le type Note ou Call | Les noms sont identiques sur le téléphone et dans Drive, et ils correspondent aux exports de DOWAY. |
| Interface | Jetpack Compose, avec un thème construit sur les tokens du design system | La liste groupée, la feuille du bas et le thème sombre demanderaient beaucoup plus de code en vues construites à la main. |
| Travaux longs | Un service de premier plan, avec une notification qui reprend la barre d'avancement | À 15 Ko/s, un appel de 41 minutes met environ 11 minutes à arriver. L'utilisateur peut quitter l'app pendant ce temps. |
| Source de vérité | Le dossier du téléphone fait foi pour les fichiers du téléphone, la liste du boîtier pour ce qui est sur le boîtier, et le dossier Drive pour ce qui est dans Drive. L'état local ne garde que ce qui ne se déduit pas de ces trois sources. | Une seule source de vérité par information. |

## Parcours

1. Au premier lancement, aucun boîtier n'est associé. L'utilisateur touche « Rechercher le boîtier », accorde la permission Bluetooth, puis associe le boîtier trouvé. L'app lit aussitôt la liste du boîtier.
2. À chaque passage au premier plan, l'app se connecte au boîtier associé et relit sa liste. La liste affiche les enregistrements du boîtier, du téléphone et de Drive, groupés par jour.
3. En sélection, « Récupérer (N) » transfère les enregistrements cochés qui sont sur le boîtier. Au premier besoin, l'app demande le dossier du téléphone.
4. « Traiter avec <assistant> » (fiche, balayage, sélection) récupère au besoin le MP3, l'envoie seul sur Drive, copie le message et ouvre Chrome. L'app récupère ensuite le VTT et le MD déposés dans le dossier Drive et prévient quand ils sont prêts. « Envoyer dans le cloud (N) » ouvre le choix des fichiers à envoyer manuellement.

## Écrans

L'app garde une seule activité. Le passage d'un écran à l'autre suit une pile d'écrans tenue dans l'activité, sans bibliothèque de navigation. Les écrans de la pile sont l'accueil, la fiche, les réglages, le prompt de synthèse, le dossier Drive et le journal. La feuille d'association et la feuille « Comment ça marche » s'affichent par-dessus l'écran en cours. Les autres messages courts de l'app s'affichent en toast ; les échecs de suppression et les avis des glissements s'affichent en snackbar.

### Premier lancement et recherche du boîtier

- L'accueil affiche la liste des enregistrements dès qu'un boîtier est associé. Sans boîtier, il affiche l'écran « Associe ton enregistreur », dont la pastille indique « Aucun boîtier », et Réglages reste accessible.
- « Rechercher le boîtier » ouvre une feuille du bas. La liaison de l'app est fermée avant la recherche, qui dure 15 secondes. Un boîtier est reconnu à son nom (`MECHEN…`) ou aux identifiants fabricant `0x1116` et `0xA724` de son annonce.
- Le message d'aide rappelle de vérifier que le boîtier est allumé et que DOWAY est fermée. Si rien n'est trouvé alors qu'un boîtier MECHEN est déjà connecté au téléphone, le message dit qu'une autre app le tient, sans doute DOWAY, et propose d'en forcer l'arrêt dans les réglages Android.
- « Associer » enregistre l'adresse et le nom du boîtier, ferme la feuille et lance la lecture de la liste. Depuis Réglages, l'association d'un nouveau boîtier remplace l'ancien.

### Liste des enregistrements

- La liste réunit trois sources : la dernière liste lue sur le boîtier, le dossier du téléphone et les MP3, VTT et MD reconnus du dossier Drive, quand Drive est activé. Elle est groupée par jour (« Aujourd'hui », « Hier », puis par exemple « Jeudi 29 octobre »), du plus récent au plus ancien. Un enregistrement absent du boîtier reste listé tant qu'un de ses fichiers existe sur le téléphone ou dans Drive.
- La pastille du boîtier montre un point plein quand la liaison est ouverte et un point vide sinon. Un toucher relance la connexion, et un échec affiche « Boîtier hors de portée. ». Tirer la liste vers le bas relit le dossier du téléphone, le dossier Drive et le boîtier.
- Les filtres sont « Tout », « Boîtier », « Téléphone » et « Drive », dans cet ordre, chacun avec son compteur. Un enregistrement apparaît dans chaque filtre où il a une copie : « Boîtier » retient ceux qui sont sur le boîtier, « Téléphone » ceux qui ont au moins un fichier sur le téléphone, et « Drive » ceux dont la liste Drive du dernier rafraîchissement contient au moins un de leurs fichiers. Sans Drive activé ou sans liste Drive, le filtre Drive compte zéro. Le compteur compte ces présences.
- Hors sélection, la barre du bas n'affiche que « Envoyer dans le cloud (n) ». Ce bouton n'apparaît que si n est supérieur à zéro et que Drive est activé. Son compteur porte sur toute la liste, et n compte les enregistrements dont le VTT ou le MD présent sur le téléphone n'est pas sur Drive ou diffère de la copie envoyée (comparaison des empreintes, comme pour l'envoi) ; l'audio est ignoré. Il ouvre la fenêtre d'envoi habituelle, avec le choix « documents seulement » préselectionné.
- En sélection, « Récupérer (N) » compte les lignes cochées présentes sur le boîtier, quel que soit leur état. Il n'est actif que si la liaison est ouverte, qu'aucune récupération ne tourne et que N n'est pas nul. Il affiche « Récupération… » pendant le travail.
- En sélection, « Envoyer (N) » n'apparaît que si Drive est activé. Il compte les enregistrements sans erreur de récupération dont au moins un fichier local requis par le dernier choix confirmé est à envoyer ou en conflit : fichier absent, document sans preuve correspondant à son empreinte actuelle, ou homonymes visibles. Sans catalogue ou destination connue, tout fichier local requis rend l'enregistrement candidat ; en documents seuls, un MP3 seul ne suffit pas. Il affiche « Envoi… » pendant le travail.
- En sélection, les boutons suivent l'ordre « Traiter (N) », « Récupérer », « Envoyer », puis « Supprimer partout » et « Libérer l'espace ». Ces deux derniers restent visibles et sont désactivés quand ils n'ont aucune cible. « Traiter (N) » lance le parcours « Traiter » sur les lignes cochées avec un seul message qui liste les N fichiers (modèle « plusieurs fichiers » de l'assistant par défaut) ; les lignes déjà traitées, en attente, occupées, en erreur de récupération ou hors de portée du boîtier en sont écartées, et une phrase les résume. Un compteur nul désactive son bouton, sauf « Envoyer » en sélection explicite lorsqu'un fichier local est disponible pour rouvrir le choix. La sélection se vide après l'action.
- Un appui long passe en sélection. La barre affiche le nombre de lignes cochées, une croix pour sortir et « Tout », qui coche les lignes du filtre en cours. Les actions portent alors sur les lignes cochées : récupérer une ligne cochée la transfère de nouveau depuis le boîtier, quel que soit son état. La sélection se vide après l'action.
- Hors sélection, glisser une tuile de gauche à droite ouvre la confirmation « Supprimer partout » pour cet enregistrement ; annuler remet la tuile en place. La glisser de droite à gauche lance le même parcours que « Traiter avec <assistant par défaut> » : récupération si besoin, envoi du MP3 sur Drive, message copié, Chrome ouvert. Un enregistrement occupé affiche « Traitement en cours. », un enregistrement en attente « En attente de <assistant>. », un enregistrement complet « Déjà traité. ». La tuile revient toujours en place ; le geste est désactivé en sélection.
- Chaque ligne affiche un badge et quatre points pour les étapes Téléphone, Transcription, Synthèse et Drive. Le badge indique l'erreur, l'étape en cours du parcours (« Récupération du MP3… », « Envoi sur Drive… »), l'attente d'un assistant (« En attente de Claude » ou « En attente de Gemini ») ou la dernière étape faite. Au rafraîchissement et au retour au premier plan, l'app cherche sur Drive les VTT et MD des enregistrements en attente, seulement si le droit complet `drive` est déjà accordé.
- Les barres de récupération et d'envoi peuvent s'afficher simultanément.

### Fiche d'un enregistrement

- Le titre donne le type, la date et l'heure, par exemple « Call · 30 oct. 16:05 ». Le sous-titre donne la durée et l'état.
- Le menu propose « Supprimer partout » et « Libérer l'espace », qui ouvrent la même confirmation que la sélection, « Refaire la synthèse avec <assistant par défaut> » et « Refaire la synthèse avec <l'autre> » (actifs quand une transcription existe et qu'aucun traitement ni attente n'est en cours), puis « Récupérer à nouveau ». La récupération n'est active que si l'enregistrement est sur le boîtier, que la liaison est ouverte et qu'aucune récupération ne tourne. Une icône « ? » ouvre la feuille « Comment ça marche ». Le lecteur est libéré avant confirmation de la suppression.
- Quand le VTT ou le MD manque, la carte du parcours propose une action principale « Traiter avec <assistant par défaut> » et, dessous, « Utiliser <l'autre assistant> ». Le parcours est décrit dans la section « Traitement par assistant ». Pendant qu'il tourne, la carte montre l'étape en cours à la place des boutons.
- Pendant l'attente, la fiche affiche une carte « <Assistant> travaille sur cet enregistrement » avec « Depuis HH:mm », et les boutons « Vérifier maintenant » (relit le dossier Drive sans restriction d'éligibilité) et « Annuler l'attente » (n'arrête pas l'assistant dans Chrome et ne touche à aucun fichier). La provenance affichée est « Claude (Drive) », « Gemini (Drive) » ou « Assistant externe ».
- Le lecteur lit le MP3 du téléphone avec `MediaPlayer` : lecture, pause, barre de position et temps en minutes et secondes. Sans MP3 sur le téléphone, la fiche affiche « Le MP3 n'est pas encore sur le téléphone. ». La lecture se met en pause quand l'app passe en arrière-plan.
- La fiche affiche le nom du fichier et son dossier. Elle se ferme d'elle-même si l'enregistrement disparaît de la liste.
- La carte du parcours affiche les quatre étapes (Téléphone, Transcription, Synthèse, Drive), la première raison utile et l'action principale. Les onglets ne portent aucune action.
- Les onglets « Synthèse » et « Transcription » montrent le MD rendu en lecture seule et les segments du VTT. Toucher un segment place le lecteur à son début et le lance ; un VTT illisible ou sans parole n'affecte que cette carte. Sans MD, l'onglet Synthèse dit « La synthèse n'existe pas encore » ; la fiche indique si le document vient de Claude, de Gemini ou d'un assistant externe, sinon elle n'affiche pas de provenance. Le titre de la fiche et de la ligne est le sujet de l'enregistrement, tiré de la première ligne `# …` du MD récupéré, sinon la date et l'heure.
- L'onglet « Transcription » affiche, quand le VTT contient des balises `<v>`, une rangée « Locuteurs » avec une puce « étiquette ✎ » par étiquette distincte, dans l'ordre d'apparition. Toucher n'importe quelle puce, ou l'étiquette affichée après l'horodatage d'un segment, ouvre un seul dialogue « Locuteurs ». Ce dialogue montre une ligne par locuteur : son étiquette d'origine (« A »), un bouton lecture qui place le lecteur au premier segment de ce locuteur et le lance, puis un champ de nom. Le champ est prérempli avec le nom courant quand il diffère de l'origine ; sinon il est vide et son texte d'aide est « (laisser A) ». Un bouton ✕ dans le champ en vide la saisie. Un champ vide laisse l'étiquette telle quelle, et vider le champ d'un locuteur déjà nommé le ramène à son étiquette d'origine. Le champ qui a le focus propose les noms du carnet, filtrés par la saisie sans tenir compte de la casse ni des accents. Quand plusieurs locuteurs finissent sous le même nom, une phrase sous la liste l'annonce (« A et B seront fusionnés. »), sans confirmation. Le dialogue rappelle que la synthèse peut être refaite avec ces noms. « Enregistrer » reste inactif tant qu'aucun locuteur ne change effectivement ou qu'un nom saisi est invalide. Les règles du nommage figurent dans la section « Noms des locuteurs ».

### Réglages

- La page Réglages ouvre des sous-écrans distincts : Boîtier, Stockage et Google Drive, Traitement. Apparence et À propos (Journal et Version) restent en bas de la page principale. Chaque sous-écran possède son retour ; les accès directs depuis les enregistrements ouvrent la rubrique concernée. Quand « Traiter » est refusé parce que l'envoi vers Drive est désactivé, le message s'affiche et l'app ouvre « Stockage et Google Drive ».
- Le sous-écran Traitement réunit, avec une ligne d'aide chacun : l'assistant par défaut (Claude ou Gemini), le prompt de synthèse, le glossaire, les locuteurs et, dans « Avancé », replié par défaut, les six messages (complet, synthèse seule et plusieurs fichiers, pour chaque assistant).
- Le prompt de synthèse s'ouvre dans son propre écran, avec ses variables `{{type}}`, `{{date}}`, `{{duree}}` et `{{intervenants}}`, et « Rétablir le prompt par défaut ». Il est inséré dans les messages par `{{synthese}}`.
- « Avancé » commence par un avertissement de confidentialité : le message contient le nom du fichier, le nom du dossier Drive et le lien du MP3, et l'audio est traité par Anthropic (Claude) ou par Google (Gemini) selon l'assistant choisi. Chaque message a sa liste de variables à insérer, une validation (« Le modèle ne peut pas être vide. ») et « Rétablir le modèle par défaut ». Un modèle identique au modèle par défaut n'est pas stocké.
- Le glossaire possède une saisie unique : chaque ligne validée devient une bulle dont la croix retire cette occurrence locale. Le collage multiligne est accepté. Enregistrer intègre aussi la saisie en attente. Les entrées conservent leurs espaces et leurs variantes, par exemple `Terme (souvent entendu : a, b)`, sans tri ni dédoublonnage. Les limites sont 500 lignes et 20 000 caractères Unicode, sans troncature. Les avertissements sur les lignes de plus de cinq mots ou terminées par `.`, `!` ou `?` ne bloquent pas l'enregistrement.
- Le glossaire entre dans le message par la variable `{{glossaire}}`. Quand il est vide, la ligne qui ne contient que cette variable disparaît avec la ligne d'introduction qui la précède si elle se termine par « : ». Son contenu n'est pas journalisé.
- La section « Locuteurs » liste le carnet des noms, du plus récent au moins récent. « Renommer » ouvre un dialogue qui part du nom actuel, et « Supprimer » demande une confirmation. Une liste vide affiche « Aucun nom enregistré. Nomme un locuteur depuis l'onglet Transcription d'un enregistrement. ». Renommer ou supprimer un nom du carnet ne modifie aucun VTT ni MD : les fichiers déjà nommés gardent leurs noms.
- La section Boîtier affiche le boîtier associé avec « Changer », la batterie en pourcentage et le stockage dans les unités affichées par DOWAY, par exemple « 23 Mo utilisés sur 59 934 Mo ». Une capacité ou un espace libre incohérent est signalé « Stockage inconnu » plutôt que converti en valeur négative. Elle règle la réduction du bruit (Coupée, Faible, Moyenne, Élevée), la durée des segments (30 minutes, 1 heure, 2 heures, 3 heures) et le rétro-éclairage (Désactivé, Activé). Le choix d'un segment écrit le réglage immédiatement, sans bouton « Enregistrer ». Une valeur lue qui n'est pas documentée n'active aucun choix et est signalée « Inconnu » ; les choix documentés restent disponibles.
- Les commandes du boîtier exigent un boîtier associé, une liaison ouverte et une lecture `0x05` valide enregistrée durablement sur cette liaison. Une reconnexion à la même adresse exige une nouvelle lecture ; un échec de sauvegarde invalide la fraîcheur. Elles sont grisées hors ligne, sans lecture fraîche, pendant leur propre écriture et pendant une récupération, une suppression du boîtier, une recherche ou une lecture déjà en cours. Une lecture invalide ou en échec sur une liaison encore ouverte les laisse grisées jusqu'à une nouvelle lecture réussie. Une seule écriture est admise à la fois, et « Changer » suit les mêmes protections.
- Après l'acquittement d'un réglage, l'app envoie `0x05`, attend la sauvegarde durable avant tout message de confirmation ou divergence, et l'affichage n'est jamais optimiste : la valeur confirmée vient de cette relecture. Si la valeur relue correspond au choix, elle devient la dernière lecture enregistrée ; si elle diffère, la dernière lecture enregistrée contient la valeur réellement relue et le résultat indique « La valeur relue diffère du réglage demandé. ». Un statut d'acquittement différent de `00` est un refus, signalé par « Le boîtier a refusé ce réglage. ». Une coupure, un délai dépassé ou une réponse invalide ne provoque aucun renvoi automatique, car la commande peut avoir été appliquée : l'app signale « Réglage non vérifié. Reconnecte le boîtier avant de réessayer. », ne conserve aucune intention de rejeu et n'affiche pas de bouton « Réessayer ». Le succès concordant affiche « Réglage appliqué et vérifié par relecture. ». Si la publication de la relecture est invalidée ou remplacée avant la projection du résultat, l’app signale également le résultat non vérifié. Les messages de confirmation et de divergence décrivent la relecture durable passée, sans affirmer que le boîtier est encore connecté ni que la valeur est affichée au moment du message.
- Hors ligne ou sans lecture fraîche sur la liaison courante, la rubrique indique « Dernières valeurs lues » : les valeurs affichées sont la dernière lecture enregistrée, pas une lecture fraîche. Sans aucune lecture, elle affiche « Non lu » plutôt qu'une valeur inventée. L'app ne change aucune valeur au démarrage ou à l'ouverture des réglages. Le support USB et le gain restent hors périmètre : l'app ne les affiche ni ne les règle.
- Stockage : « Changer » ouvre le sélecteur de dossiers. Le changement est refusé pendant un transfert, avec le message « Attends la fin du transfert pour changer de dossier. ».
- Google Drive : l'interrupteur « Envoyer vers Drive » demande aussitôt l'accord de Google. Une fois activé, la section affiche le compte et l'entrée « Dossier ». « Déconnecter » révoque l'accès de l'app avec `AuthorizationClient.revokeAccess`, en utilisant l'adresse du compte lue par `about.get`, puis désactive l'envoi. Désactiver l'envoi efface les erreurs d'envoi.
- Sous Google Drive, la ligne repliable « Diagnostic Google » affiche le nom de paquet de l'app installée, l'empreinte SHA-1 du certificat qui signe l'APK installé (lue à l'exécution, au format `AA:BB:…`) et le dernier refus d'autorisation avec sa date, ou « aucune » (gardé en mémoire, perdu à la fermeture de l'app). « Copier » copie le nom de paquet et l'empreinte. Une phrase rappelle que ces deux valeurs doivent être celles de l'identifiant OAuth Android dans Google Cloud.
- Apparence : « Clair », « Sombre » ou « Système ».
- À propos ouvre le journal et affiche la version installée.

### Dossier Drive

- La liste « Dossiers connus » montre les dossiers que l'app a créés et ceux ouverts une fois avec le sélecteur Google. « Dictée » apparaît en tête tant qu'il n'est pas connu, comme dossier par défaut créé au premier envoi. Un dossier devenu inaccessible (supprimé, dans la corbeille ou sans droit d'ajout) s'affiche grisé avec la mention « Inaccessible ».
- Un toucher choisit le dossier et revient aux réglages. « Nouveau dossier » demande un nom et crée le dossier à la racine du Drive.
- L'icône ✕ en bout de ligne retire un dossier connu de la liste, sans confirmation et sans toucher au dossier dans Drive. Si c'était le dossier de dépôt, l'app revient au dossier par défaut « Dictée ». Le dossier retiré peut revenir par « Autre dossier… ».
- « Autre dossier… » ouvre le sélecteur Google, réglé pour les dossiers. Le dossier retenu est contrôlé (`capabilities.canAddChildren`, hors corbeille, type dossier), puis ajouté aux dossiers connus.

### Journal

- Une ligne par événement : heure, source et message. Les sources sont APP, BLE, FS, DRIVE et ASSISTANT. Une ligne d'erreur commence par « erreur : » et s'affiche en rouge.
- Les filtres sont « Tout », « Erreurs », « Bluetooth », « Drive » et « Assistant ».
- Le journal garde les lignes des huit dernières heures, dans un fichier par jour. L'écran et l'export ignorent les lignes plus anciennes, et le démarrage de l'app les supprime des fichiers.
- « Copier » copie les lignes affichées avec le filtre en cours. « Exporter » partage un fichier `.txt` des huit dernières heures par le partage d'Android. « Vider » efface le journal après confirmation.

## Données

### Enregistrement

| Champ | Origine |
|---|---|
| Nom | 14 chiffres `AAAAMMJJhhmmss` formant une date valide, lus dans la liste du boîtier ou dans un nom de fichier |
| Type | Indicateur de la liste : `01` donne Note et `00` donne Call. Une autre valeur, ou une valeur absente, donne Note, avec une ligne au journal. Pour un enregistrement connu seulement par ses fichiers, le type vient du préfixe. |
| Taille sur le boîtier | Liste du boîtier |
| Durée | Taille divisée par 4 000 octets par seconde (MP3 à 32 kbit/s constant), affichée en minutes arrondies, ou en secondes sous une minute |
| Fichiers | `<Type>-<nom>.mp3`, `.vtt` et `.md` dans le dossier du téléphone ; les VTT et MD créés par l'app ou déposés par un autre outil sont reconnus. |

### État affiché

L'état se calcule à chaque rafraîchissement à partir des trois sources, des travaux en cours et des erreurs. La première règle vraie l'emporte.

| Ordre | État | Condition |
|---|---|---|
| 1 | Erreur | La dernière tentative de récupération ou d'envoi a échoué et n'a pas été reprise avec succès. |
| 2 | Récupération p % | Le transfert Bluetooth de cet enregistrement est en cours. |
| 3 | Envoi… | Un envoi de cet enregistrement vers Drive est en cours. |
| 3 bis | Étape du parcours « Traiter » | Une étape du parcours (récupération du MP3, envoi sur Drive, ouverture de l'assistant) tourne pour cet enregistrement. |
| 4 | Sur Drive | Le MP3 est dans le dossier Drive et chaque fichier du téléphone y est aussi. |
| 5 | Prêt | Le MP3, le VTT et le MD sont sur le téléphone. |
| 6 | Récupéré | Au moins un fichier de l'enregistrement est sur le téléphone. |
| 7 | Sur le boîtier | L'enregistrement n'est que sur le boîtier. |

### État local

Le fichier `state.json`, version 11, du stockage interne ne garde que ce qui ne se déduit pas des trois sources :

- l'adresse et le nom du boîtier associé ;
- la dernière lecture valide du boîtier (`0x05` : batterie, capacité, espace libre, réduction du bruit, durée des segments, rétroéclairage), rattachée à l'adresse associée et remplacée à chaque nouvelle lecture ;
- la dernière liste lue sur le boîtier (nom, taille, indicateur), remplacée à chaque lecture et utilisée quand le boîtier est hors de portée ;
- l'adresse du dossier du téléphone (URI de l'arborescence choisie) ;
- l'activation de Drive, le compte Google autorisé, les dossiers Drive connus (identifiant, nom, origine) et le dossier choisi ;
- le dernier choix d'envoi Drive confirmé et les preuves d'envoi des VTT/MD (destination, nom, identifiant Drive et empreinte SHA-256) ;
- la dernière erreur par enregistrement et par étape (récupération ou envoi), gardée après un redémarrage ;
- le carnet des noms de locuteurs, avec l'instant de dernière utilisation de chaque nom ;
- les sujets des enregistrements (titre `# …` du MD récupéré) ;
- l'assistant par défaut, le prompt de synthèse et le glossaire, et si la feuille « Comment ça marche » a été vue ;
- les six modèles de message, quand ils sont personnalisés ;
- les attentes d'un assistant (enregistrement, assistant, instant, et pour « Refaire la synthèse » l'instantané des MD déjà sur Drive), les documents récupérés (nom, identifiant Drive, SHA-256, origine) et les problèmes de récupération ;
- le thème.

La version 11 supprime l'ancien circuit : les tâches de transcription et de synthèse en cours sont abandonnées avec une ligne au journal (« Traitements abandonnés : … »), les clés chiffrées, les fichiers privés de synthèse et le travail périodique d'avant sont retirés, et aucun VTT ni MD existant n'est touché. Les sujets déjà enregistrés sont conservés.

Le fichier est écrit dans un fichier temporaire puis renommé. Un fichier illisible est mis de côté sous `state.json.bad`.

L'app reprend l'état de la version 0.1.5 au premier lancement : elle garde l'adresse et le nom du boîtier, et le dossier Drive choisi devient un dossier connu qui reste choisi. Les MP3 laissés par la 0.1.5 dans le stockage interne sont seulement comptés au journal.

## Récupération par Bluetooth

- La liaison s'ouvre au passage au premier plan, au toucher sur la pastille, au geste de rafraîchissement et après une association. Elle se ferme quand l'app passe en arrière-plan, sauf pendant une récupération ou une suppression du boîtier, et à la fin de l'opération faite en arrière-plan. À chaque fermeture, l'app demande la coupure, attend que Android la confirme (2 secondes au plus) avant de libérer le GATT, et le libère aussi dès que le boîtier coupe : une liaison laissée ouverte sans propriétaire empêche le boîtier, qui n'accepte qu'un appareil, de se reconnecter. Le journal note la confirmation ou son absence. Chaque opération GATT (MTU, découverte des services, activation des notifications, écriture) n'est terminée que par le rappel de son propre type : un second rappel de MTU, que le boîtier ou Android peut envoyer, est ignoré et noté au journal, et ne termine pas la découverte des services. Une découverte qui ne trouve aucun service est refaite une fois. Le boîtier lance son propre échange de MTU en plus de celui de l'app : la découverte des services n'est lancée qu'après les deux rappels de MTU (1,5 seconde d'attente au plus), car une découverte lancée pendant l'échange du boîtier reste bloquée jusqu'à ce qu'il raccroche (statut 19). Le boîtier raccroche environ 5 secondes après la connexion s'il n'a rien reçu (statut 19) : si la liaison est coupée pendant l'ouverture, l'ouverture est refaite après 1 seconde, trois essais au plus, et chaque nouvel essai est noté au journal. Pendant l'ouverture, la coupure d'un essai n'est pas signalée au reste de l'app : elle ne l'est qu'une fois l'issue connue (dernier essai raté, ou coupure juste après l'ouverture), sinon un essai refait avec succès serait quand même tenu pour coupé.
- La séquence de connexion et de lecture de la liste est celle de [`protocole-v05.md`](protocole-v05.md) : appairage rejoué, numéro de série, informations, mise à l'heure, `0x18` avec `00`, puis `0x0a`. La réponse à `0x05` est décodée à chaque ouverture de liaison — y compris lorsqu'elle sert une récupération, une suppression ou un réglage — et publiée avec l'adresse du boîtier avant les opérations qui utilisent la session. Une lecture reçue pour une adresse qui n'est plus associée est ignorée, et une coupure ou un échec de lecture conserve la dernière valeur valide sans la présenter comme fraîche.
- Le transfert utilise `0x0b`. Le flux est écrit dans `<nom>.mp3.part`, dans le cache de l'app, puis contrôlé (taille annoncée et en-tête MP3). Le fichier valide est copié dans le dossier du téléphone sous `<Type>-<nom>.mp3`, en remplaçant un fichier du même nom en cas de nouvelle récupération, puis le fichier du cache est supprimé.
- Les récupérations passent l'une après l'autre, de la plus ancienne à la plus récente. Une récupération interrompue ne lance aucune reprise Bluetooth automatique.
- Aucune écriture d'enregistrement ni suppression automatique ne modifie le boîtier. Seule la suppression manuelle confirmée ci-dessous envoie une commande de suppression.

## Suppression unifiée

- Deux actions, « Supprimer partout » et « Libérer l'espace », sont proposées en sélection et dans le menu de la fiche, avec la même confirmation.
- « Supprimer partout » efface l'enregistrement du boîtier, du téléphone et de Drive, partout où une copie existe et peut être effacée. Sans Drive activé, le niveau Drive est ignoré et la confirmation le dit. Si Drive est activé et le dossier choisi mais que sa liste est absente ou illisible, la confirmation le dit (« Drive illisible : ses copies ne seront pas touchées. ») et le bilan signale un échec du niveau Drive. Si le dossier du téléphone est choisi mais illisible, la confirmation le dit aussi.
- « Libérer l'espace » n'efface que les niveaux inférieurs au plus haut niveau présent. Le MP3 du boîtier n'est effacé que si un MP3 complet existe sur le téléphone, ou si une copie du MP3 figure sur Drive pour la destination courante ; sans cela, le boîtier est gardé, car il porte la dernière copie. Le téléphone est effacé si le VTT et le MD ont une copie Drive confirmée pour leur version actuelle, même sans MP3 sur Drive : la perte du MP3 du téléphone est alors voulue. Un enregistrement dont la récupération est en erreur n'est jamais touché par cette action, car son MP3 du téléphone peut être tronqué. Un enregistrement qui n'est que sur le boîtier n'est pas touché. Drive n'est jamais modifié par cette action.
- Une copie Drive d'un VTT ou d'un MD du téléphone est confirmée quand le fichier figure dans la liste Drive du dernier rafraîchissement et qu'un reçu correspond à ce fichier et à l'empreinte actuelle du fichier du téléphone ; sans empreinte connue, elle ne l'est pas. Pour un document absent du téléphone, le fichier de la liste et son reçu suffisent. Une présence non confirmée ne suffit jamais à effacer le téléphone. Un enregistrement sans cible pour « Libérer l'espace » est ignoré.
- Au moment d'exécuter, sous le verrou de transfert et après la garde, l'app relit le dossier du téléphone et ses empreintes, recalcule le plan, et n'exécute que l'intersection avec le plan confirmé. Un changement qui retire des cibles est écrit au journal et signalé par « Suppression réduite : l'état a changé depuis la confirmation (voir le journal) », sauf si un échec est déjà signalé.
- La confirmation est unique. Son titre est « Supprimer partout ? » ou « Libérer l'espace ? », et, avec une seule cible, elle nomme l'enregistrement (sujet, sinon date). Elle compte les enregistrements par niveau, par exemple « 2 enregistrements seront effacés : 2 du boîtier, 1 du téléphone, 1 de Drive. ». « Libérer l'espace » ajoute que les copies Drive sont conservées. Quand le boîtier et le téléphone d'un enregistrement sont effacés sans copie Drive de son MP3, il ajoute « Le MP3 ne sera plus conservé nulle part. » ; avec plusieurs enregistrements concernés, il indique leur nombre (« Le MP3 de 2 enregistrements ne sera plus conservé nulle part. »).
- Une cible occupée bloque toute la confirmation, qui nomme les enregistrements concernés. Est occupé un enregistrement en récupération, en traitement, en envoi ou en attente de l'un de ces travaux. La garde de suppression couvre aussi les envois Drive et la mise à la corbeille : un envoi admis avant la confirmation rend le plan bloqué.
- Après « Supprimer », la fenêtre se ferme et rien d'autre ne s'ouvre. Un message court (snackbar) n'apparaît qu'en cas d'échec : « Suppression incomplète : » suivi de la première cause, et le détail de chaque échec est écrit au journal. La liste Drive et le dossier du téléphone sont relus quand la suppression les a touchés.
- Les niveaux s'exécutent dans l'ordre Drive, téléphone, boîtier. L'échec d'un niveau n'empêche ni les autres niveaux du même enregistrement, ni les autres enregistrements, sauf l'arrêt de lot du boîtier décrit plus bas. Un enregistrement sans aucune copie restante disparaît de la liste, et la fiche ouverte revient à la liste.
- Une demande de traitement admise protège ses cibles dès sa réception et jusqu'à la fin du parcours interactif ; sans sélection explicite, la suppression est bloquée pendant ce parcours. Une demande de traitement chevauchant une suppression réservée est refusée. Une suppression ne lance ni récupération ni traitement.

Niveau Drive :

- Le niveau Drive place dans la corbeille les fichiers MP3, VTT et MD reconnus de l'enregistrement dans le dossier Drive choisi (`trashed = true`), récupérables pendant 30 jours. Un fichier déjà absent (404) compte comme réussi. Les reçus de ces fichiers sont retirés de l'état local, puis la liste Drive est relue.
- Le droit `drive.file` ne permet de supprimer que les fichiers créés par l'app. Un fichier qui ne l'a pas été peut refuser la suppression : l'échec est signalé. Hors ligne ou sans autorisation, le niveau Drive est aussi signalé en échec.

Niveau boîtier :

- Chaque nom est envoyé par `0x0d` avec ses 14 octets ASCII ; une relecture complète par `0x18 00` puis `0x0a` confirme sa disparition. Une coupure, un délai dépassé ou une liste incomplète arrête le lot sans renvoi automatique. Un boîtier hors de portée fait échouer ce niveau, sans relance automatique. Les refus et les erreurs sont écrits au journal.

Niveau téléphone :

- Seuls les MP3, VTT et MD reconnus dans le dossier choisi sont supprimés. Le dossier et les travaux sont revalidés avant suppression. Une erreur sur un fichier n'annule pas les succès précédents : les autres fichiers sont tentés, les refus sont nommés et le dossier est relu ; une relecture impossible est signalée.
- Une récupération visant une cible en cours de suppression est refusée ; une cible d'une récupération déjà préparée est revalidée avant son transfert si une suppression est intervenue entre-temps.
- Après suppression, un fichier local reste « Fait », sinon une copie distante confirmée affiche « Sur Drive » et une copie inconnue « Absent ». L'étape Drive dépend du choix d'envoi et des reçus de la destination courante. La ligne demeure si le boîtier ou Drive contient encore un fichier reconnu, même uniquement VTT ou MD ; sinon elle disparaît et la fiche revient à la liste. Un audio encore sur le boîtier reste récupérable. Rien n'est automatiquement récupéré ni produit ; les documents uniquement distants ne sont pas téléchargeables dans la fiche.

## Stockage sur le téléphone

- Au premier besoin d'écrire (première récupération), l'app ouvre le sélecteur de dossiers d'Android, placé sur Téléchargements. L'utilisateur y crée ou choisit un dossier, par exemple « Dictée ». L'app garde une permission persistante sur ce dossier.
- Réglages permet de changer de dossier. L'app rend la permission de l'ancien dossier, et les fichiers déjà écrits y restent.
- L'app lit le dossier à l'ouverture, au rafraîchissement et après chaque écriture. Elle ne retient que les fichiers dont le nom suit `Note-` ou `Call-`, puis 14 chiffres et l'extension `.mp3`, `.vtt` ou `.md`.
- Une écriture passe par un fichier `.part`. L'ancien fichier du même nom est mis de côté en `.old`, le nouveau prend le nom définitif, puis les restes sont nettoyés. Le dossier doit accepter le renommage.
- Si la permission est perdue ou si le dossier a disparu, l'app affiche « Dossier du téléphone inaccessible. Choisis-le de nouveau dans Réglages. ».

## Envoi vers Google Drive

- Le droit de base est `drive.file`. Le droit complet `drive` s'ajoute par autorisation incrémentale au premier « Traiter avec… » ou « Vérifier maintenant », et à l'envoi d'un VTT ou d'un MD d'assistant retouché (voir « Fichiers d'un assistant refusés par Drive ») ; un refus n'affecte pas le reste. Un utilisateur qui avait accordé `drive.readonly` est invité à accorder `drive` au prochain usage. L'app demande un jeton avant chaque requête Drive. Sur une erreur 401, elle efface le jeton en cache (`clearToken`), en redemande un et refait l'appel une seule fois. Les délais sont de 30 secondes pour la connexion et de 120 secondes pour la lecture.
- Un refus de l'autorisation (écran Google fermé, erreur de Google Play Services, accès accordé sans jeton ou sans la portée demandée) donne un message court en français : écran fermé, code 10 `DEVELOPER_ERROR` (l'identifiant OAuth Android ne correspond pas au nom de paquet ou à l'empreinte SHA-1), codes 16 et 12501 (annulée), code 7 (pas de réseau), tout autre code avec son numéro et son nom, ou portée non accordée avec son nom. Le journal (source DRIVE) garde le message, le code, le nom du statut et la portée demandée (`drive.file` ou `drive`), jamais un jeton ni une adresse e-mail. Les erreurs levées avant l'écran Google reçoivent le même traitement.
- Dossier par défaut : quand Drive est activé sans dossier choisi, l'app cherche « Dictée » parmi les dossiers connus, puis dans Drive (requête sur le nom, limitée par Google aux dossiers accessibles à l'app). Sans résultat, elle crée « Dictée » à la racine. Ce choix se fait au premier envoi.
- Liste et fiche ouvrent le même dialogue : « MP3 + VTT + MD » ou « VTT + MD », avec le compte, le dossier, le nombre d'enregistrements et les documents manquants. Le dernier choix confirmé est conservé dans `state.json` ; annuler ne change pas ce choix et ne lance aucun envoi. Les anciens états migrent avec le choix « MP3 + VTT + MD » et sans preuve d'envoi. La sélection explicite et l'action secondaire d'une fiche terminée permettent de changer de choix. Les reprises repassent par le dialogue.
- Les entrées Drive accessibles à l'application sont lues page par page avec leur identifiant. Le droit `drive.file` ne donne pas une vue générale du Drive : un fichier existant mais non visible à l'application peut ne pas être détecté. Un MP3 existant n'est jamais remplacé ; son ancien nom sans préfixe (`<nom>.mp3`) compte aussi. Un MP3, VTT ou MD reconnu présent seulement dans Drive crée une ligne dans la liste.
- Les VTT et MD sont comparés par empreinte SHA-256 et preuve d'envoi, propre au compte, au dossier et à l'identifiant Drive. Un document sans preuve ou modifié est créé ou remplacé par téléversement reprenable, y compris un VTT DOWAY visible du même nom : il n'y a pas de règle « ne jamais remplacer » pour les VTT/MD envoyés. Les homonymes visibles sont signalés comme conflit plutôt que de choisir arbitrairement. La preuve est enregistrée après contrôle de taille et une erreur d'écriture arrête le lot ; une erreur d'envoi ne crée pas de preuve et les succès précédents restent acquis.
- Les fichiers locaux restent en place. Les documents absents ne sont pas créés par l'envoi. Le parcours Drive exige les VTT et MD courants prouvés et, selon le choix, le MP3 distant ; une synthèse issue d'un ancien VTT ne termine pas le parcours.

- Récupération des documents d'un assistant : voir la section « Traitement par assistant ». Les fichiers récupérés ont une preuve d'envoi, pour ne pas être renvoyés, et sont fusionnés à la liste `drive.file`. Limite : un fichier supprimé dans Drive reste connu jusqu'à la prochaine relecture. Un fichier retouché ensuite sur le téléphone se renvoie avec le droit `drive` : voir « Fichiers d'un assistant refusés par Drive » ci-dessous.

**Fichiers d'un assistant refusés par Drive.** Un VTT ou un MD créé par un assistant n'est pas un fichier de l'app : avec `drive.file`, Drive refuse sa mise à jour par un 403 (raison `appNotAuthorizedToFile`, « The user has not granted the app … access to the file … »). Le renvoi vient d'un contenu différent de la preuve d'envoi, par exemple après le renommage des locuteurs, qui réécrit le VTT du téléphone.
- *Avant l'envoi.* Si l'envoi doit mettre à jour un document récupéré chez un assistant et que le droit `drive` manque, l'app affiche « Dictée a besoin du droit complet sur Drive… » puis l'écran de Google (autorisation incrémentale), et reprend l'envoi une fois le droit accordé. Si le droit est donné, il sert au jeton de tout l'envoi : la liste du dossier voit alors les fichiers de l'assistant et la mise à jour passe.
- *403 de ce type.* Le refus est définitif pour ce fichier : l'app ne le retente pas d'elle-même, ne crée jamais un fichier du même nom à côté de celui de l'assistant, et remet la preuve d'envoi qu'elle avait retirée. Le journal (source DRIVE) reçoit une seule ligne, sans identifiant de projet ni de fichier. L'étape Drive de l'enregistrement passe en erreur « Accès Drive à accorder » (erreur d'envoi gardée dans l'état local) et le bouton « Accorder l'accès Drive et relancer » remplace « Réessayer l'envoi ». Cette action demande le droit `drive` s'il manque, retire l'état, puis rouvre la fenêtre d'envoi pour cet enregistrement seul.
- *Suppression.* La mise à la corbeille Drive (« Supprimer partout ») utilise le droit complet `drive` s'il est déjà accordé, sans écran de Google, et sinon `drive.file`. Sans le droit complet, la suppression d'un VTT ou d'un MD d'assistant est refusée avec le message « fichier créé par ton assistant, Dictée n'a pas encore le droit complet sur Drive. Accorde-le avec « Traiter avec… », « Vérifier maintenant » ou « Accorder l'accès Drive et relancer », puis supprime à nouveau. »
- *Envoi groupé.* Un enregistrement en état « Accès Drive à accorder » est laissé de côté par l'envoi groupé et le compteur d'envoi ; seul un envoi explicite (fiche, bouton) le reprend. Un autre 403 (quota, droits insuffisants) reste une erreur d'envoi ordinaire.
- *Limite.* Sans le droit `drive`, l'app ne voit que les fichiers qu'elle a créés ou récupérés. Un VTT ou un MD d'assistant copié à la main sur le téléphone, sans être passé par « Vérifier sur Drive », est invisible avec `drive.file` : un envoi le créerait en double. Le droit `drive`, une fois accordé, supprime ce risque (la liste voit tout le dossier).

## Travaux longs

- Un service de premier plan exécute les récupérations et les envois. Il déclare le type `dataSync`, et `connectedDevice` quand la permission Bluetooth est accordée. Il garde le processeur éveillé une heure au plus.
- Sa notification, sur le canal « Travaux en cours », reprend le texte de la barre d'avancement. Sur Android 13 et plus, l'app demande la permission de notification au premier travail long de chaque lancement. Un refus n'arrête pas le travail : seule la notification manque.
- Une récupération et un envoi peuvent tourner en même temps, mais jamais deux récupérations ni deux envois.
- WorkManager ne sert qu'à récupérer les fichiers d'un assistant : un travail périodique (15 minutes au plus court, réseau requis) n'existe que tant qu'au moins une attente est ouverte. Il est planifié à l'ouverture de la première attente, arrêté quand plus aucune attente ne reste, et arrêté de lui-même 2 heures après la dernière attente. Il ne demande jamais d'accord Google : sans le droit complet `drive`, il ne fait rien.

## Traitement par assistant

- **Une seule action.** « Traiter avec <assistant par défaut> » et « Utiliser <l'autre> » font tout : (1) récupérer le MP3 sur le boîtier s'il n'est pas sur le téléphone, (2) l'envoyer seul dans le dossier Drive choisi, sans dialogue, s'il n'y est pas, (3) construire le message, le copier (presse-papiers marqué sensible sur Android 13 et plus) et ouvrir Chrome (`com.android.chrome`, à défaut le navigateur par défaut) sur `https://claude.ai/new?q=` ou `https://gemini.google.com/app?q=` (au-delà de 8 000 caractères d'adresse, `?q=` est omis), puis (4) enregistrer l'attente. Un toast dit « Message copié. S'il n'apparaît pas dans le champ, colle-le. ». Chaque étape finie relance le calcul de ce qu'il reste à faire : une permission demandée en route (Bluetooth, dossier du téléphone, accord Google) reprend le parcours à son retour, et une étape qui n'aboutit pas n'est pas retentée en boucle.
- **Étapes affichées.** La fiche et la liste montrent l'étape en cours : « Récupération du MP3… », « Envoi du MP3 sur Drive… », « Découpe et envoi des parties… » (MP3 long seulement), « Ouverture de <assistant>… ».
- **Refus.** Drive désactivé (« Active l'envoi vers Drive pour utiliser un assistant. », avec ouverture des réglages Drive), attente déjà ouverte (« En attente de <assistant>. »), enregistrement occupé (« Traitement en cours. »), déjà traité (« Déjà traité. »), boîtier hors de portée quand le MP3 n'est que sur le boîtier (« Le boîtier est hors de portée. Rapproche-le et réessaie. »), MP3 introuvable ou ambigu sur Drive, MP3 long qui n'est plus sur le téléphone (« Ce MP3 est trop long pour Claude et n'est plus sur le téléphone. Récupère-le d'abord. »), et Gemini sans transcription existante (« Gemini ne lit pas l'audio sur Drive. Transcris d'abord avec Claude, puis refais la synthèse avec Gemini. ») : le connecteur Drive de Gemini ne lit pas l'audio, il lit le VTT.
- **Premier usage.** Une feuille « Comment ça marche » en trois temps s'ouvre avant le premier lancement. « Ne plus afficher » y est coché par défaut ; l'icône « ? » de la fiche la rouvre à tout moment, sans bouton « Continuer ».
- **Messages.** Six modèles, un par assistant et par variante : complet (MP3 sur Drive), synthèse seule (transcription existante, lien du VTT) et plusieurs fichiers. Variables : `{{fichier}}`, `{{nom}}`, `{{lien_drive}}`, `{{audio}}`, `{{dossier}}`, `{{type}}`, `{{date}}`, `{{duree}}`, `{{synthese}}`, `{{glossaire}}` ; `{{vtt}}` et `{{lien_vtt}}` pour la synthèse seule ; `{{liste_fichiers}}` et `{{nombre}}` pour plusieurs fichiers. Le remplacement se fait en un seul passage ; une variable sans valeur dans la variante est laissée telle quelle et signalée à l'enregistrement du modèle. Chaque modèle demande à l'assistant de commencer le MD par une ligne `# <titre court de 3 à 8 mots>`.
- **MP3 long.** Claude n'importe pas un fichier de plus de 10 Mo par le connecteur Drive. Au-dessus de 9 000 000 octets (environ 37 min au débit du boîtier, 4 000 octets par seconde), l'étape « Découpe et envoi des parties » coupe le MP3 du téléphone entre deux trames, sans le ré-encoder, en parties de 10 minutes au plus et de 8 000 000 octets au plus. Elles sont déposées dans le dossier `<Note|Call>-<nom>.parties`, créé dans le dossier Drive choisi, sous les noms `<Note|Call>-<nom>_01.mp3`, `_02.mp3`… (trois chiffres au-delà de 99 parties) ; une partie déjà présente avec la bonne taille n'est pas renvoyée, une partie de taille différente est remplacée. Le MP3 d'origine est toujours envoyé entier, comme avant, et n'est jamais modifié. Dans le message complet, `{{lien_drive}}` devient le lien du dossier des parties et `{{audio}}` liste les parties en demandant à Claude de les recoller dans l'ordre en un seul MP3 avant de transcrire, pour que la séparation des locuteurs reste cohérente sur toute la durée ; sans parties, `{{audio}}` vaut « le MP3 ». Un modèle personnalisé sans `{{audio}}` garde son texte, mais reçoit tout de même le lien du dossier des parties. Un lot écarte les enregistrements longs (« trop long, à traiter seul »). Les dossiers de parties ne sont pas supprimés par « Supprimer partout » : ils se suppriment dans Drive.
- **VAD et prétraitement audio (voix faibles).** Les modèles de Claude demandent `vad_filter=True` et, si des voix faibles semblent coupées, de baisser seulement `threshold` (pas de 0.05, jamais sous 0.30) et `speech_pad_ms` (pas de 100, jamais au-delà de 800) après avoir lu `VadOptions()` ; les défauts relevés dans faster-whisper 1.2.1 sont `threshold` 0.5, `speech_pad_ms` 400, `min_silence_duration_ms` 2000. Aucun modèle par défaut ne filtre ni ne débruite l'audio. Les deux modèles de transcription de Claude donnent la commande d'installation exacte `pip install "faster-whisper==1.2.1" "av<19"`, avec sa raison : faster-whisper 1.2.1 déclare `av>=11` sans borne haute, `pip` installe PyAV 19.1.0, qui a supprimé le paramètre `metadata_errors` que `faster_whisper/audio.py` 1.2.1 passe à `av.open`, et `decode_audio` échoue (`TypeError: open() got an unexpected keyword argument 'metadata_errors'`). PyAV 15 à 18.1.1 décodent correctement. Si `decode_audio` échoue malgré tout, les modèles demandent un repli : décoder le MP3 avec `ffmpeg -i <fichier>.mp3 -f f32le -ac 1 -ar 16000 -`, lire la sortie avec `numpy.frombuffer(..., dtype=numpy.float32)` et passer ce tableau au modèle. Ce repli ne filtre rien ; ce n'est pas l'étape facultative de `pretraitement-audio.md`. **À retirer :** la contrainte `av<19` (et le repli, s'il n'a plus de raison d'être) quand une version de faster-whisper publiée sur PyPI contiendra le correctif déjà présent sur sa branche `master` (kwargs conditionnels selon la version de PyAV) ; la dernière publiée au 20/12/2026 est la 1.2.1. Une étape ffmpeg facultative (`highpass=f=80,dynaudnorm=f=250:g=15:m=10`, WAV 16 kHz mono temporaire, partie par partie, jamais sur Drive) et un protocole d'évaluation A/B sont décrits dans [`pretraitement-audio.md`](pretraitement-audio.md) ; le filtre ne deviendra le comportement par défaut que si l'A/B le justifie sur de vrais enregistrements, ce qui n'a pas été mesuré. Références : arXiv 2512.17562 et 2603.04710 (le débruitage dégrade le taux d'erreur de mots de Whisper), 2402.08021 et 2501.11378 (les hallucinations viennent des passages sans parole) ; numéros indiqués par le demandeur, non relus.
- **Gemini.** Gemini ne lit pas l'audio dans Drive. Il ne sert donc qu'à la synthèse, à partir d'un VTT produit avec Claude : « Traiter avec Gemini » est refusé tant que la transcription n'existe pas, et « Refaire la synthèse avec Gemini » reste disponible.
- **Sujet.** Le titre de cette première ligne devient le sujet de l'enregistrement dans la liste et la fiche (3 à 80 caractères, guillemets et point final retirés). Sans titre valide, le sujet en place ne change pas et l'affichage reste la date et l'heure. Un nouveau MD récupéré remplace le sujet.
- **Plusieurs fichiers.** « Traiter (N) » envoie un seul message qui liste les N fichiers, un lien par MP3. Une attente est ouverte pour chacun. Les enregistrements écartés (en attente, occupés, déjà traités, en erreur de récupération, hors de portée du boîtier, sans MP3) sont résumés dans une phrase.
- **Récupération.** Le dossier Drive choisi est listé avec `mimeType` et `md5Checksum` ; les fichiers `<nom>.vtt` et `<nom>.md` sont téléchargés (`alt=media`) puis écrits sur le téléphone par `.part` puis `.old`, sans jamais remplacer un fichier local existant. Un VTT doit passer la validation WebVTT, en UTF-8, 5 Mio au plus (MD : 1 Mio) ; un VTT invalide n'est pas écrit (« VTT invalide » avec la raison) mais le MD est tout de même récupéré. Elle a lieu au rafraîchissement et au retour au premier plan pour les attentes ouvertes, par « Vérifier maintenant », et par le travail périodique. Quand le VTT et le MD sont sur le téléphone, l'attente se ferme.
- **Notification.** À la fin d'une attente, le canal « Résultats des traitements » affiche « Transcription et synthèse prêtes » ; un toucher ouvre la fiche. Une notification par enregistrement ; aucune si sa fiche est à l'écran. Un refus de la permission n'empêche rien d'autre.
- **Refaire la synthèse.** « Refaire la synthèse avec <assistant> » (menu de la fiche, et snackbar après un renommage de locuteurs) utilise le message « synthèse seule » : le VTT est envoyé sur Drive s'il n'y est pas ou a changé, et l'app garde l'instantané (identifiant et empreinte) des `<nom>.md` déjà sur Drive. Seul un fichier absent de cet instantané est accepté comme nouvelle synthèse ; il remplace le MD local, dont l'ancienne version reste à côté en `.old`, et ferme l'attente. Le VTT n'est jamais touché. Deux nouveaux fichiers homonymes sont un conflit signalé.
- **Confidentialité.** Aucun serveur de l'app : le MP3 est lu dans Drive par Anthropic (Claude) ou par Google (Gemini), selon l'assistant choisi. Le message reste dans le presse-papiers et dans l'historique de Chrome ; le journal ne garde que le nom de l'assistant et du fichier, jamais le contenu du message ni des documents.

## Noms des locuteurs

Le nommage remplace les étiquettes des locuteurs, c'est-à-dire la valeur des balises `<v>` du VTT, par des noms saisis dans l'app, et garde l'étiquette d'origine pour pouvoir y revenir. `dictee-diarize` produit des étiquettes d'une lettre (A, B, C…) que le MD ne cite pas : le nommage ne touche donc jamais au MD. Il écrit le VTT, puis l'app refait le MD à partir de ce nouveau VTT. Il n'envoie rien vers Drive.

- **Un seul écran pour tous les locuteurs.** Le dialogue « Locuteurs » de la fiche applique toutes les correspondances (locuteur vers nom, ou retour à l'origine) en une seule écriture du VTT. Un locuteur absent des correspondances, ou sans changement effectif, reste inchangé. Un locuteur se repère par son nom courant et son origine : deux locuteurs fusionnés sous le même nom ont chacun leur ligne.
- **Disponibilité.** Le nommage exige un VTT local lisible. Sans VTT, l'app répond « Le VTT n'est pas disponible sur le téléphone. ». Il est refusé, sans rien écrire, avec « Locuteur introuvable. » quand un locuteur n'existe plus dans le VTT, avec « Nom invalide. » quand un nom est invalide et avec « Aucun nom modifié. » quand il n'y a aucune correspondance ou que chaque nom égale déjà le nom courant. Un retour à l'origine n'est pas soumis à la limite de 40 caractères.
- **Nom valide.** L'app retire les espaces aux bords du nom. Le résultat fait de 1 à 40 caractères Unicode et tient sur une seule ligne. Les caractères `<`, `>` et `&` sont interdits : ils ne sont ni échappés ni remplacés, et un nom qui en contient n'est pas accepté. « Enregistrer » reste alors inactif.
- **Étiquette d'origine.** Un renommage écrit la balise `<v.spk-A Marie>` : la classe `spk-` garde l'étiquette d'origine (`A`), qui doit correspondre à `[A-Za-z0-9_-]+`. Une balise qui porte déjà une classe `spk-` la garde, avec sa place : l'origine reste la même après plusieurs renommages. Les autres classes sont préservées, et la classe `spk-` s'ajoute après elles. Pour un locuteur dont l'étiquette ne correspond pas à ce motif, aucune classe n'est posée et le retour à l'origine est impossible. Le champ prérempli, la phrase de fusion et les puces suivent le nom courant ; la lecture des segments (`WebVtt`) rend toujours ce nom.
- **Retour à l'origine.** Rétablir l'origine retire la classe `spk-` et remet l'étiquette : `<v A>`, ou `<v.loud A>` s'il reste une autre classe. Une origine rétablie n'entre pas dans le carnet.
- **Réécriture du VTT.** Seule la valeur des balises `<v>` qui ouvrent le payload d'un segment, comme les lit l'onglet Transcription, et dont le locuteur figure dans les correspondances, change, avec la classe `spk-` décrite plus haut. Toutes les correspondances sont appliquées en une passe : échanger deux noms est donc possible. Les autres classes, les horodatages, les blocs `NOTE`, `STYLE` et `REGION`, les balises au milieu d'un segment et le texte restent identiques à l'octet près. Le VTT réécrit est relu par le contrôle WebVTT avant d'être promu par `.part` / `.old`, et un résultat invalide n'est jamais écrit. Si le VTT a changé depuis sa lecture, l'écriture est refusée avec « Le VTT a changé. ».
- **Fusion.** Plusieurs locuteurs envoyés vers le même nom, ou un nom égal à celui d'un locuteur laissé tel quel, fusionnent les locuteurs : toutes les balises concernées prennent ce nom, et chacune garde sa classe `spk-`. Une fusion se défait donc : vider les champs des locuteurs fusionnés rend chaque étiquette d'origine. Aucune confirmation n'est demandée ; le dialogue annonce la fusion avant l'enregistrement, mais pas une fusion déjà enregistrée.
- **Synthèse.** Après un renommage réussi, le toast affiche « Locuteurs renommés. » avec l'action « Refaire la synthèse avec <assistant par défaut> », qui lance le parcours de la variante « synthèse seule ». Le MD existant n'est ni modifié ni refait automatiquement.
- **Échec.** Un échec avant l'écriture du VTT ne change rien et affiche seulement la raison. Si le VTT est écrit mais que l'état local ne peut pas être enregistré, le toast affiche « VTT renommé, mais l'état local n'a pas pu être enregistré. » et le journal garde une ligne d'erreur. Dans tous les cas où le VTT est écrit, le dossier est relu.
- **Provenance.** Le nommage ne réécrit pas la provenance du MD.
- **Drive.** Le VTT renommé a une nouvelle empreinte et redevient candidat à « Envoyer (N) » selon les règles d'envoi, comme le MD une fois refait. Aucun envoi n'est lancé par le nommage.
- **Carnet.** Chaque nom utilisé (hors origine rétablie) entre dans le carnet avec l'instant de son utilisation. Un nom déjà présent, sans tenir compte de la casse ni des accents, est remplacé par la nouvelle saisie et passe en tête. Un renommage réussi écrit une ligne « Locuteurs renommés » au journal, en source APP.

## Journal

- Chaque ligne a la forme `HH:mm:ss SOURCE message`.
- Le journal note les lancements d'assistant, les envois de MP3, les récupérations de VTT et de MD, les écritures sur le téléphone, les échecs et les abandons de la migration, sans contenu de fichier.
- La source ASSISTANT note l'assistant et le nom du fichier, jamais le contenu du message ni des documents.
- Les requêtes Drive sont journalisées sans en-têtes ni corps : méthode, chemin, statut, durée et taille. Un refus d'autorisation Google est journalisé en erreur, avec son code, le nom du statut et la portée.
- Les trames Bluetooth sont journalisées en hexadécimal, précédées de TX ou RX.

## Erreurs et reprise

| Situation | Comportement |
|---|---|
| Boîtier hors de portée à l'ouverture | La pastille passe au point vide, la liste s'appuie sur la dernière liste lue, et « Récupérer » se grise. |
| Coupure ou silence de 20 secondes pendant un transfert | Le fichier partiel est supprimé, l'enregistrement passe en erreur et la file s'arrête. |
| Aucune réponse à `0x0b` en 5 secondes | L'enregistrement passe en erreur et la file s'arrête. |
| Refus de `0x0b`, taille inattendue ou en-tête MP3 absent | L'enregistrement passe en erreur et la file continue avec le suivant. |
| Erreur 401 de Drive après le nouvel essai | L'envoi s'arrête avec le message « Accès Google à renouveler ». Les fichiers restent à envoyer. |
| Dossier Drive inaccessible | L'envoi est annulé avec un message. L'app ne remplace jamais le dossier choisi sans action de l'utilisateur. |
| Attente d'assistant sans résultat | L'attente reste ouverte, sans limite, jusqu'à « Annuler l'attente » ; le travail périodique s'arrête 2 heures après la dernière attente. |
| Fichier de l'assistant invalide ou trop volumineux | Il n'est pas écrit ; la fiche en donne la raison, et les autres fichiers sont tout de même récupérés. |
| Dossier du téléphone inaccessible ou plein | L'écriture échoue, l'enregistrement passe en erreur, la file s'arrête et le message renvoie vers Réglages. |
| Suppression : un niveau en échec, boîtier hors de portée compris | Les autres niveaux et enregistrements sont tentés, sans relance automatique. Un message court renvoie au journal. |

## Architecture du code

### Unités en Kotlin pur, testées sans Android

| Fichier | Rôle |
|---|---|
| `Frame.kt`, `V05Session.kt` | Trames du protocole, session et transfert |
| `BoxStatus.kt`, `BoxSettingsFlow.kt`, `BoxReadingPublisher.kt`, `BoxSettingsPresentation.kt` | État lu par `0x05`, enregistrement et écriture des réglages du boîtier, règles de la section Boîtier |
| `RecordName.kt` | Lecture et écriture des noms, type, durée, types MIME |
| `RecordingState.kt` | Liste réunie, compteurs et état affiché à partir des sources, des travaux et des erreurs |
| `RecoveryJob.kt`, `SendJob.kt` | File de récupération et file d'envoi |
| `PhoneDeletion.kt`, `PhoneDeletionOrchestrator.kt`, `PhoneDeletionPresentation.kt` | Préparation, coordination et présentation de la suppression locale |
| `UnifiedDeletion.kt`, `UnifiedDeletionOrchestrator.kt`, `UnifiedDeletionPresentation.kt` | Ciblage de « Supprimer partout » et « Libérer l'espace », ordre d'exécution et texte de confirmation |
| `RecordingLocation.kt` | Filtres par emplacement et compteur de l'envoi dans le cloud |
| `DriveClient.kt` | Dossiers (à la racine ou dans un dossier), listes, téléversement, renouvellement du jeton |
| `Mp3Splitter.kt`, `PartsJob.kt` | Découpe d'un MP3 long entre deux trames en parties de dix minutes, envoi des parties dans le dossier `.parties` de Drive |
| `AssistantTemplates.kt`, `AssistantLaunch.kt`, `AssistantFlow.kt`, `AssistantFetch.kt` | Modèles et variables des six messages, adresse et prérequis du lancement, plan du parcours « Traiter » (étapes, refus, lot), plan et exécution de la récupération des VTT/MD |
| `FetchSchedule.kt` | Règle du travail périodique de récupération (attente ouverte, 2 heures) |
| `RecordingSubject.kt` | Sujet d'un enregistrement tiré du titre `# …` du MD |
| `LegacyCleanup.kt`, `TreatmentForm.kt`, `SpeakerRenamer.kt` | Nettoyage de l'ancien circuit au passage à la version 11, formulaire du glossaire et du prompt, réécriture groupée du VTT |
| `GattOps.kt` | Attente de l’opération GATT en cours, terminée par le seul rappel de son type |
| `GoogleDiagnostic.kt` | Messages des refus d'autorisation Google, ligne de journal, format de l'empreinte SHA-1 |
| `Journal.kt` | Journal sur huit heures et ses filtres |
| `LocalState.kt` | Lecture, écriture et reprise de `state.json` |
| `SpeakerNames.kt`, `SpeakerRenamePresentation.kt` | Étiquettes, réécriture du VTT, carnet des noms et textes du renommage groupé |
| `WebVtt.kt` | Validation du VTT |
| `SynthesisPrompt.kt` | Prompt de synthèse par défaut et ses variables |

### Unités Android

| Fichier | Rôle |
|---|---|
| `BleLink.kt`, `BoxConnection.kt` | Liaison Bluetooth, recherche et connexion au boîtier |
| `PhoneFolder.kt`, `PhoneStore.kt` | Accès au dossier du téléphone par le Storage Access Framework |
| `GoogleAuth.kt` | Autorisation Google, jeton, révocation et lecture détaillée du résultat de l'écran d'accord |
| `WorkService.kt`, `AssistantFetchWorker.kt`, `AssistantNotifier.kt` | Service de premier plan, travail périodique de récupération des fichiers de l'assistant, notification « Transcription et synthèse prêtes » |
| `ui/AssistantHelpSheet.kt`, `ui/AssistantsSection.kt` | Feuille « Comment ça marche » et éditeurs des six messages |
| `AssistantIntents.kt` | Presse-papiers et ouverture de Chrome |
| `AppState.kt` | État observé par l'interface et actions de l'app |
| `DicteeApp.kt`, `MainActivity.kt` | Application, activité unique et pile d'écrans |
| `ui/Theme.kt`, `ui/Tokens.kt` | Tokens du design system en thème clair et sombre |
| `ui/…Screen.kt`, `ui/AssociateSheet.kt` | Un fichier par écran : accueil, liste, fiche, réglages, dossier Drive, journal, feuille d'association |
| `ui/Components.kt`, `ui/Rows.kt`, `ui/Dialogs.kt`, `ui/Modifiers.kt`, `ui/Playback.kt` | Composants partagés et lecteur audio |

Les dépendances comprennent Jetpack Compose (nomenclature, UI, foundation, material3, activity-compose), les coroutines Kotlin, WorkManager, Markwon pour le Markdown et `play-services-auth` 22.0.0, la version que cite la documentation de `revokeAccess`. Le lecteur audio utilise `MediaPlayer` d'Android.

### Design system

L'app suit le design system commun de la stack, Stack UI. Ses valeurs viennent de son fichier `tokens.json`, dont une copie fidèle se trouve dans `app/src/test/resources/stack-ui/tokens.json` : `TokensTest` compare les deux palettes, les rayons, les hauteurs, les opacités et l'échelle typographique à cette copie, et échoue dès qu'une valeur dérive ou qu'un jeton de couleur n'est ni repris ni ignoré volontairement. Les valeurs ci-dessous sont celles de `Tokens.kt`.

| Token | Clair | Sombre |
|---|---|---|
| Fond | `#FFFFFF` | `#0B0B0B` |
| Surface (carte) | `#FFFFFF` | `#151515` |
| Texte | `#0B0B0B` | `#ECECEC` |
| Texte secondaire | `#5C5C5C` | `#A3A3A3` |
| Bordure | `#E2E2E2` | blanc à 12 % |
| Discret (tuile, pastille neutre, encart) | `#F3F3F3` | `#1C1C1C` |
| Bouton principal | `#0B0B0B`, texte `#FFFFFF` | `#F3F3F3`, texte `#0B0B0B` |
| Bouton secondaire et champ | `#ECECEC` | `#242424` |
| Interrupteur éteint | `#8A8A8A` | `#8A8A8A` |
| Réussite | `#05713A` sur `#DCF3E5` | `#4CC38A` sur vert à 16 % |
| Avertissement | `#7C4A00` sur `#FFF1CC` | `#F5B83D` sur ambre à 16 % |
| Erreur | `#B3130B` sur `#FDE4E1` | `#FF7B72` sur rouge à 16 % |
| Focus clavier | `#1F5FE0` | `#6C9BFF` |

Les aplats gris remplacent les contours : un champ ou un bouton secondaire n'a pas de bordure, et seule une carte garde un trait, avec une ombre douce en clair. Un bouton pressé prend la teinte du survol du design system, puisqu'un survol n'existe pas sur mobile.

La police d'interface est Figtree (graisses 400, 500, 600 et 700, en police variable) et la police à chasse fixe JetBrains Mono, embarquées dans l'app. Les titres sont en 700, le texte courant est à 15 sp. Le rayon est de 10 dp pour les boutons et les champs, de 12 dp pour les lignes et les encarts, de 16 dp pour les cartes et les dialogues, et les pastilles sont en pilule. Les boutons font 44 dp de haut, 36 dp pour le bouton compact (texte de 13 sp, zone tactile de 48 dp). L'icône de l'app est un D blanc sur fond noir, dessiné pour le lanceur dans la zone sûre des icônes adaptatives, avec la même forme en couche monochrome pour les icônes thématiques. Dans l'en-tête, l'icône est un carré noir incliné de 10° portant ce D, et elle s'inverse en thème sombre : le carré devient clair et le D sombre, ce qui tient lieu du liseré que le design system demande pour un carré presque noir sur fond sombre.

## Vérifications

### Par les tests et la compilation

1. Les tests du protocole passent.
2. Les noms se lisent et s'écrivent dans les deux sens, préfixes compris, et la durée se calcule à partir de la taille.
3. Le calcul de l'état affiché donne la valeur attendue pour chaque ligne du tableau « État affiché ».
4. La détection des fichiers déjà présents dans Drive tient compte des noms préfixés et des noms de la version 0.1.5. Une erreur 401 déclenche un seul nouvel essai avec un jeton neuf.
5. Les tokens de `Tokens.kt` correspondent à la copie de `tokens.json`.
6. Le décodage de `0x05` rejette les longueurs invalides, les valeurs inconnues restent identifiables, les commandes des trois réglages sont relues avant confirmation et aucun rejeu n'est conservé après une coupure.
7. Les six modèles se rendent sans variable résiduelle, l'adresse est encodée en UTF-8 par pourcent et limitée à 8 000 caractères, le découpage d'un MP3 en parties et leur envoi, le plan du parcours (étapes, refus, lot, MP3 long, Gemini), la récupération avec ou sans remplacement du MD, le sujet tiré du titre, la règle du travail périodique et la migration de `state.json` sont couverts.
8. Les codes d'erreur Google donnent leur message, la ligne de journal du refus ne contient ni jeton ni adresse, et l'empreinte SHA-1 est formatée en paires hexadécimales séparées par deux-points.
9. L'APK se compile et le lint passe.

### Sur un téléphone

Le parcours Claude (lancement, dépôt du `.vtt` et du `.md` dans le dossier Drive avec un type MIME texte, récupération) était validé à la main avant la version 0.14.0 ; le parcours complet de cette version reste à tester sur appareil : « Traiter » depuis la fiche, le balayage et la sélection de plusieurs fichiers, avec Claude et avec Gemini (dont le préremplissage par `?q=` n'est pas vérifié), la reprise après chaque permission demandée en route, la notification, le travail périodique et « Refaire la synthèse ».

L'association se fait une fois, et l'app s'ouvre ensuite sur la liste. La liste montre les mêmes enregistrements que DOWAY, avec le bon type. « Récupérer » écrit les MP3 préfixés dans le dossier choisi. « Envoyer » les dépose dans « Dictée » sans créer de doublon avec les fichiers de la version 0.1.5 ni avec les exports de DOWAY. Une récupération continue écran éteint, et un boîtier éteint pendant un transfert ne laisse aucun fichier partiel.

Les étiquettes d'une lettre (A, B, C…) d'un VTT diarisé que le MD ne cite pas ont conduit au nommage groupé du VTT. À vérifier sur appareil : nommer plusieurs locuteurs d'un coup, utiliser « Refaire la synthèse » depuis la snackbar, réutiliser un nom sur un second enregistrement, envoyer vers Drive et lire les fichiers distants.

Pour la 0.9.0, la recette matérielle des réglages du boîtier reste à faire, avec un accord explicite avant toute modification réelle du boîtier : comparer la batterie et le stockage avec DOWAY, régler puis relire chaque niveau de bruit, chaque durée de segment et les deux états du rétro-éclairage, vérifier les valeurs après reconnexion, puis mettre le boîtier hors de portée pour contrôler les choix grisés et l'affichage des dernières valeurs. La compilation ne prouve pas l'effet réel des réglages.

Pour la suppression unifiée, la recette physique reste à faire avec des fichiers d'essai sauvegardés : « Supprimer partout » et « Libérer l'espace », en sélection et dans la fiche, avec et sans Drive activé, boîtier hors de portée, refus d'une cible occupée, les deux gestes et l'absence de fenêtre de résultat. Il faut y vérifier aussi qu'un VTT ou un MD modifié depuis l'envoi n'est pas libéré du téléphone par « Libérer l'espace » et qu'un enregistrement dont la récupération a échoué n'est pas touché. Une compilation ne prouve pas une suppression réelle. Les tests Android doivent aussi être exécutés sur appareil ; la compilation ne les exécute pas.

