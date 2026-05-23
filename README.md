# Chat Raw JSON

Mod client Forge pour Minecraft 1.20.4.

Il observe les jeux de rapidite dans le chat et les overlays HUD, affiche les evenements dans une page web locale, puis envoie automatiquement les reponses resolues selon la configuration.

Console web locale :

```text
http://127.0.0.1:18765/
```

Fichier de log :

```text
logs/chat_raw_json.jsonl
```

## Build Forge

Java 17 est requis. Le depot contient un wrapper Gradle.

```powershell
.\gradlew.bat build
```

Le JAR Forge est genere dans :

```text
build/libs/chatrawjson-1.0.0.jar
```

Place ce JAR dans le dossier `mods` d'une instance Minecraft Forge `1.20.4` avec Forge `49.2.0` ou plus recent.

## Raccourcis

```text
F7 = ouvrir le menu des timings et des types actifs
F8 = activer/desactiver le logger
```

## Configuration

Au premier jeu detecte, le mod cree :

```text
config/chatrawjson-timings.properties
```

Chaque type de jeu possede :

```properties
COPY_OR_WRITE.minMs=1800
COPY_OR_WRITE.maxMs=2800
COPY_OR_WRITE.enabled=true
```

Pour le mode anagramme `UNSCRAMBLE_TEXT`, le mod cree aussi :

```text
config/chatrawjson-dictionary.txt
```

Ajoute un mot par ligne. Le filtre utilise le nombre de caracteres, la premiere lettre indiquee par la majuscule, puis les lettres proposees.
