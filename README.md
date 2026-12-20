# Dictée

Dictée is an Android app that downloads the recordings of a MECHEN V05 voice recorder over Bluetooth Low Energy, stores them in a folder on the phone and can upload them to a Google Drive folder. Transcription and summarization are done by the user's own AI assistant (Claude or Gemini), launched from the app. It is an independent project with no affiliation to MECHEN or to the publisher of the DOWAY app.

## Ce que fait l'application

Dictée récupère par Bluetooth les enregistrements d'un enregistreur MECHEN V05 et les range dans un dossier du téléphone. Elle peut aussi les envoyer dans un dossier Google Drive. Chaque enregistrement est un fichier MP3 que le boîtier envoie tel quel.

L'application réunit les enregistrements du boîtier, du téléphone et de Drive dans une même liste groupée par jour. Elle permet d'écouter un enregistrement et garde un journal des échanges avec le boîtier.

« Traiter avec Claude » ou « Traiter avec Gemini » fait tout en un geste : l'application récupère le MP3 sur le boîtier si besoin, l'envoie sur Drive, copie un message et ouvre Chrome. L'assistant lit le MP3 et dépose la transcription (VTT) et la synthèse (MD) dans le même dossier Drive ; l'application les récupère seule et prévient quand elles sont prêtes. Plusieurs enregistrements peuvent être traités avec un seul message. L'assistant par défaut, le prompt de synthèse, le glossaire et les messages se règlent dans Réglages, rubrique Traitement.

## État

La version actuelle est la 0.16.1. La récupération par Bluetooth, le stockage dans un dossier du téléphone, l'envoi vers Google Drive, l'écoute, le journal, le traitement par Claude ou Gemini (transcription, synthèse, noms des locuteurs) et la suppression unifiée sont disponibles. La recette sur appareil de cette version reste à faire. [docs/specification.md](docs/specification.md) décrit la version livrée.

## Matériel

L'application est testée avec un MECHEN V05. Elle demande Android 12 (API 31) ou plus récent.

## Vie privée

L'application n'a pas de serveur à elle. Les fichiers restent sur le téléphone et dans le Google Drive de l'utilisateur. L'envoi vers Drive utilise le droit `drive.file`, qui limite l'application aux fichiers et aux dossiers qu'elle a créés ou que l'utilisateur a ouverts avec elle.

Les actions « Traiter avec… » et « Vérifier maintenant » demandent en plus, une seule fois et au premier usage, le droit complet `drive`. Il sert à lire les fichiers qu'un assistant dépose dans le dossier choisi, et à renvoyer un de ces fichiers retouché sur le téléphone (renommage des locuteurs) : `drive.file` ne permet de modifier que les fichiers créés par l'application. Avec ce droit, l'application pourrait lire et modifier tout le Drive, mais elle ne touche qu'au dossier choisi. Un utilisateur qui avait déjà accordé `drive.readonly` doit accorder `drive` : l'écran Google s'ouvre au prochain « Traiter avec… », « Vérifier maintenant » ou envoi d'un fichier d'assistant retouché. Le traitement par assistant ne passe pas par un serveur de l'application : le MP3 est lu dans Drive par Anthropic (Claude) ou par Google (Gemini), selon l'assistant choisi. Le message et l'adresse ouverte restent dans le presse-papiers (marqué sensible) et dans l'historique de Chrome ; le journal de l'application ne garde que le nom de l'assistant et du fichier.

## Installer

Chaque version est publiée sur la [page des releases](../../releases) du dépôt, avec un APK signé nommé `dictee-<version>.apk`. L'installation demande Android 12 ou plus récent et se fait directement sur le téléphone :

1. Télécharger `dictee-<version>.apk` depuis la dernière release.
2. Ouvrir le fichier téléchargé. Android demande d'autoriser l'installation depuis l'application qui l'a ouvert, navigateur ou gestionnaire de fichiers.
3. Confirmer l'installation.

L'envoi vers Google Drive fonctionne sans configuration avec cet APK. Comme l'APK ne vient pas du Play Store, Android ou Play Protect peut afficher un avertissement ou proposer d'analyser l'application.

Les versions publiées sont signées avec la même clé, donc une nouvelle version s'installe par-dessus la précédente et conserve les réglages. Un APK compilé soi-même est signé par une autre clé : Android refuse alors de l'installer par-dessus l'APK publié, et l'application déjà installée doit d'abord être désinstallée. Les notes de chaque release donnent l'empreinte SHA-1 du certificat de signature, et la commande `apksigner verify --print-certs dictee-<version>.apk` affiche celle de l'APK téléchargé.

Désinstaller l'application efface ses données internes : le nom et l'adresse de l'enregistreur mémorisé, le choix du dossier du téléphone, le compte et le dossier Drive, le thème, le journal des sept derniers jours et les fichiers temporaires. Les enregistrements déjà copiés dans le dossier du téléphone ou envoyés dans Drive ne sont pas touchés, et l'application ne supprime rien sur l'enregistreur. Pour retirer l'accès accordé à Drive, il faut lancer l'action « Déconnecter » de la ligne Compte, dans les réglages, avant de désinstaller. Cet accès se retire aussi à tout moment depuis la liste des applications tierces du compte Google.

## Compiler

Le projet demande un JDK 17 et le SDK Android 35. Le fichier `mise.toml` déclare le JDK, que [mise](https://mise.jdx.dev) installe :

```sh
mise install
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

Les commandes Gradle s'exécutent dans un shell où mise est activé, ou préfixées par `mise exec --`. Le SDK Android se trouve par la variable `ANDROID_HOME`, que `mise.toml` fixe à `~/Android/Sdk`, ou par un fichier `local.properties` qui contient `sdk.dir`. L'APK de la variante debug est produit dans `app/build/outputs/apk/debug/`.

## Google Drive pour qui compile

L'envoi vers Drive demande un identifiant OAuth que la personne qui compile l'application crée elle-même. Cet identifiant n'est pas nécessaire pour compiler ni pour exécuter les tests. Les étapes sont les suivantes :

1. Créer un projet Google Cloud.
2. Activer l'API Google Drive dans ce projet. Le bouton « Autre dossier… » demande aussi l'API Google Picker.
3. Configurer l'écran de consentement OAuth.
4. Créer un identifiant OAuth de type Android avec le nom de paquet `top.supergeoff.dictee` et l'empreinte SHA-1 de la clé qui signe l'APK.

Si l'envoi vers Drive affiche une erreur d'autorisation, ouvrir Réglages > Stockage et Google Drive > Diagnostic Google : l'écran donne le nom de paquet et l'empreinte SHA-1 de l'APK installé, ainsi que le dernier refus. Ces deux valeurs doivent être celles de l'identifiant OAuth Android. Le journal (filtre Drive) détaille le code d'erreur.

Le traitement par assistant demande le droit `drive`, un droit restreint, sans pour autant imposer de vérification pour un usage personnel. La marche à suivre :

1. Dans Google Cloud, **Écran de consentement > Accès aux données** (Data Access), ajouter la portée `https://www.googleapis.com/auth/drive` (« Voir, modifier, créer et supprimer tous vos fichiers Google Drive »). Elle remplace `drive.readonly`, qui n'est plus demandée.
2. Publier l'écran en « In production » (« Publish app »), sans soumettre de vérification : Google l'admet pour un usage personnel, moins de 100 utilisateurs.
3. Au premier usage d'un bouton « Traiter avec… », Google affiche l'écran « Google n'a pas validé cette appli ». Choisir « Paramètres avancés », puis « Accéder à Dictée (non sécurisé) », puis accorder le droit.

Sans cette publication, l'écran reste en « Testing » et l'autorisation expire au bout de sept jours.

Sans le droit `drive` dans l'écran de consentement, ou tant qu'il n'est pas accordé, l'envoi d'un VTT ou d'un MD créé par un assistant échoue avec « Drive a répondu 403 : The user has not granted the app … write access to the file … ». L'enregistrement affiche alors « Accès Drive à accorder » avec le bouton « Accorder l'accès Drive et relancer » ; l'application ne retente pas d'elle-même.

Tant que l'écran de consentement est en état « Testing », le compte Google utilisé doit être ajouté comme utilisateur test, et les autorisations expirent au bout de sept jours. Publier l'écran de consentement « In production » supprime ces deux limites. Le droit `drive.file` n'est pas un droit sensible, donc il n'exige aucune vérification ; `drive` (comme `drive.readonly`) en exige une pour une diffusion large, d'où l'écran « appli non vérifiée » à passer en usage personnel. L'affichage d'un nom et d'un logo demande en revanche une vérification de la marque.

Pour l'APK debug, l'empreinte se lit avec `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android`. Si la clé de signature change, l'empreinte doit être mise à jour dans Google Cloud.

## Publier une version

La publication demande un trousseau de signature que la personne qui publie conserve hors du dépôt. Elle passe par `scripts/release.sh`, qui lit les variables d'environnement suivantes :

| Variable | Contenu |
| --- | --- |
| `DICTEE_KEYSTORE` | Chemin du trousseau de signature, au format PKCS12 ou JKS. Le script résout un chemin relatif depuis le dossier où il est lancé, alors que Gradle lancé seul le résout depuis le dossier `app` |
| `DICTEE_KEYSTORE_PASSWORD` | Mot de passe du trousseau |
| `DICTEE_KEY_ALIAS` | Alias de la clé dans le trousseau |
| `DICTEE_KEY_PASSWORD` | Mot de passe de la clé. Absente, la variable prend la valeur de `DICTEE_KEYSTORE_PASSWORD`, ce qui convient à un trousseau PKCS12, dont la clé a le mot de passe du trousseau. Elle ne sert qu'à un trousseau JKS dont la clé a son propre mot de passe |
| `DICTEE_EXPECTED_SHA1` | Empreinte SHA-1 attendue du certificat de signature. Facultative, mais le script avertit quand elle manque |

Si l'une des trois premières variables manque, `./gradlew assembleRelease` réussit mais produit un APK non signé, `app-release-unsigned.apk`.

Les étapes sont les suivantes :

1. Augmenter `versionCode` et `versionName` dans `app/build.gradle.kts`, puis valider et pousser la modification. Android refuse une mise à jour dont le `versionCode` n'est pas supérieur à celui de la version installée.
2. Exporter les variables ci-dessus dans le shell.
3. Lancer `scripts/release.sh --dry-run`. Le script lance les tests, construit l'APK de release, contrôle sa signature avec `apksigner` et affiche l'empreinte SHA-1 du certificat. Il laisse l'APK dans `build/release/dictee-<version>.apk` et s'arrête avant de créer le tag.
4. Lancer `scripts/release.sh` sans option. Le script refait les mêmes contrôles, crée le tag `v<version>`, le pousse sur `origin` et crée la release GitHub avec l'APK joint.

Le script s'arrête avec un message et un code de sortie non nul si l'arbre git est modifié, si le trousseau est absent ou incomplet, si le tag `v<version>` existe déjà en local ou sur `origin`, si `versionName` n'a pas la forme `X.Y.Z`, ou si l'empreinte du certificat diffère de `DICTEE_EXPECTED_SHA1`. Une publication sans option demande aussi que le commit courant soit déjà sur `origin` et que `gh` soit installé et connecté. Le script cherche `apksigner` dans la version stable la plus récente des build-tools du SDK Android que désigne `ANDROID_HOME`, `ANDROID_SDK_ROOT` ou `local.properties`. Il lance Gradle sans daemon, ne transmet les mots de passe qu'à Gradle et les efface dès que Gradle a fini. Si la création de la release échoue après l'envoi du tag, il affiche la commande à relancer. Les arguments placés après `--` sont transmis à Gradle.

La clé de signature doit rester la même d'une version à l'autre : Android refuse une mise à jour signée par une autre clé, et l'identifiant OAuth de Google Cloud est lié à l'empreinte SHA-1 de cette clé. Le trousseau doit aussi être sauvegardé hors de la machine de publication. Ni le trousseau ni ses mots de passe n'entrent dans le dépôt.

## Protocole

Le protocole Bluetooth du boîtier est décrit dans [docs/protocole-v05.md](docs/protocole-v05.md). La spécification du produit se trouve dans [docs/specification.md](docs/specification.md).

## Avertissement

Dictée est un projet indépendant. Il n'a aucun lien avec MECHEN ni avec l'éditeur de l'application DOWAY. Ces marques sont citées pour décrire la compatibilité.

## Licence

Le code est publié sous licence Apache-2.0 (fichier [LICENSE](LICENSE)). Les polices Figtree et JetBrains Mono sont sous licence SIL Open Font License, et les icônes viennent de Material Symbols sous licence Apache-2.0. Les textes de ces licences se trouvent dans le dossier [licenses/](licenses/).
