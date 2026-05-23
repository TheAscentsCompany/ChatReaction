# ChatReaction - Documentation technique

## Objectif

ChatReaction est un mod client Forge 1.20.4 qui observe les messages systeme du chat Minecraft et certains overlays HUD afin d'isoler les jeux de rapidite, reconstruire leur intitule, detecter leur type, afficher les informations utiles dans une page web locale, puis envoyer automatiquement les reponses resolues dans le chat.

## Raccourcis

| Touche | Action |
| --- | --- |
| F7 | Ouvre la GUI de configuration des timings |
| F8 | Active/desactive le logger |

## Sources observees

### Chat

Le mod intercepte les messages ajoutes au chat via `ChatComponent`.

Il ignore les messages de joueurs signes (`MessageSignature != null`) et ne traite que les messages systeme.

La detection principale se base sur une ligne contenant :

```text
Jeu de rapidite
```

Quand ce header est detecte, le mod capture les 3 lignes de chat suivantes dans une fenetre de 1 seconde.

### Overlay HUD

Le mod observe aussi certains messages HUD via `Gui` :

| Source | Description |
| --- | --- |
| TITLE | Titre affiche au centre |
| SUBTITLE | Sous-titre affiche au centre |
| ACTIONBAR | Message au-dessus de la hotbar |

## Console web et format de sortie

Au premier evenement, le mod demarre une console web locale et ouvre le navigateur sur :

```text
http://127.0.0.1:18765/
```

Chaque jeu detecte reste aussi enregistre dans `logs/chat_raw_json.jsonl`.
La page affiche les derniers evenements sous forme de cartes lisibles : source, type, statut, texte Minecraft nettoye, et reponse. Quand la reponse apparait dans le texte intercepte, elle est encadree en rouge directement dans le message. Elle est aussi affichee en badge rouge sous la carte.

Format general :

```text
===== CHATRAWJSON MESSAGE BEGIN =====
SOURCE: CHAT_BLOCK
TYPE: COPY_OR_WRITE
STATUS: SOLVED
MIN_MS: 1500
MAX_MS: 2800
REPONSE: Exemple
AUTO_SEND_SCHEDULED_MS: 2137
TEXTE_MINECRAFT:
...
RAW:
...
JSON_BRUT:
...
===== CHATRAWJSON MESSAGE END =====
```

Si plusieurs reponses sont possibles, les propositions suivantes sont affichees une par une :

```text
===== CHATRAWJSON PROPOSITION =====
TYPE: UNSCRAMBLE_TEXT
DELAY_MS: 2137
REPONSE: Exemple
AUTO_SEND_SCHEDULED_MS: 0
===== CHATRAWJSON PROPOSITION =====
```

Les types resolus comme `COPY_OR_WRITE`, `CALCULATION`, `SYMBOL_EQUATION`, `UNSCRAMBLE_TEXT` et `HOVER_TEXT` sont envoyes automatiquement dans le chat apres le delai configure. Les types d'action comme `CLICK_FAST`, `CRAFT`, `TEXT_GAP` et `UNKNOWN_SPEED_GAME` ne sont pas envoyes comme texte.

## Types d'evenements geres

### COPY_OR_WRITE

Detecte les consignes de recopie ou reecriture.

Exemples :

```text
Ecris le texte - Lasser
Recopie le mot - Exemple
Reecris le texte - Bonjour
```

Sortie :

```text
TYPE: COPY_OR_WRITE
STATUS: SOLVED
REPONSE: Lasser
```

### CALCULATION

Detecte et resout les calculs simples.

Operations gerees :

| Operation | Exemple |
| --- | --- |
| Addition | `123 + 945` |
| Soustraction | `90 - 12` |
| Multiplication | `7 * 8`, `7 x 8` |
| Division | `20 / 4` |

Exemple :

```text
Resolus le calcul
123 + 945
```

Sortie :

```text
TYPE: CALCULATION
STATUS: SOLVED
REPONSE: 1068
```

### SYMBOL_EQUATION

Detecte les equations avec symboles.

Exemple :

```text
Trouvez l'equation
♪ + ♪ + ♪ = 24
❂ + ❂ + ❂ = 15
♪ + ❂ + ✗ = 34
```

Resolution :

```text
♪ = 8
❂ = 5
✗ = 21
```

Sortie :

```text
TYPE: SYMBOL_EQUATION
STATUS: SOLVED
REPONSE: 21
```

Le solveur garde une memoire courte entre blocs consecutifs afin de resoudre les equations coupees en plusieurs messages.

### UNSCRAMBLE_TEXT

Detecte les textes a dechiffrer/anagrammes.

Exemple :

```text
Dechiffrez le texte
nLratnee
```

Regles :

1. Le mod prend le dernier texte non vide comme anagramme.
2. Il filtre le dictionnaire par nombre de caracteres.
3. Il utilise la lettre majuscule comme indice de premiere lettre.
4. Il compare les lettres proposees avec les lettres du candidat.

Exemple :

```text
nLratnee
```

La majuscule `L` indique que le mot commence probablement par `L`.

Sortie :

```text
TYPE: UNSCRAMBLE_TEXT
STATUS: SOLVED
REPONSE: Lanterne
```

Si plusieurs mots correspondent, les propositions supplementaires sont affichees avec un delai configure par `UNSCRAMBLE_TEXT.minMs` et `UNSCRAMBLE_TEXT.maxMs`.

### CLICK_FAST

Detecte les jeux demandant de cliquer rapidement.

Exemples :

```text
Sois le premier a cliquer
Ici !
```

Sortie :

```text
TYPE: CLICK_FAST
STATUS: SOLVED
REPONSE: CLICK_EVENT:run_command:/commande_du_serveur
```

Si le message Minecraft contient un `clickEvent`, le mod execute automatiquement l'action du message apres le delai configure pour `CLICK_FAST`. Les actions gerees sont `run_command`, `suggest_command` et `copy_to_clipboard`.

### HOVER_TEXT

Detecte les jeux utilisant un tooltip au survol.

Le mod lit les champs JSON :

```text
hoverEvent.contents
hoverEvent.value
```

Sortie possible :

```text
TYPE: HOVER_TEXT
STATUS: SOLVED
REPONSE: mot_du_tooltip
TOOLTIP: mot_du_tooltip
```

### TEXT_GAP

Detecte les textes a trou.

Etat actuel :

```text
TYPE: TEXT_GAP
STATUS: IDENTIFIED_NEEDS_PATTERN
```

Ce type est reconnu mais necessite encore des exemples reels pour etre resolu correctement.

### CRAFT

Detecte les jeux de craft.

Exemple :

```text
Fabrique - 1 Livre
```

Sortie :

```text
TYPE: CRAFT
STATUS: IDENTIFIED
REPONSE: 1 Livre
```

### UNKNOWN_SPEED_GAME

Fallback quand le mod detecte un bloc de jeu mais ne reconnait pas encore le pattern.

Sortie :

```text
TYPE: UNKNOWN_SPEED_GAME
STATUS: NEEDS_PATTERN
```

Ces blocs doivent etre utilises pour ajouter de nouvelles regles.

## Configuration des timings

Le mod cree automatiquement :

```text
config/chatrawjson-timings.properties
```

Chaque mode possede un delai minimum, un delai maximum en millisecondes, et une option `enabled` qui controle l'envoi automatique.

Exemple :

```properties
default.minMs=1800
default.maxMs=2800
default.enabled=true

COPY_OR_WRITE.minMs=1800
COPY_OR_WRITE.maxMs=2800
COPY_OR_WRITE.enabled=true

CALCULATION.minMs=1800
CALCULATION.maxMs=2800
CALCULATION.enabled=true

SYMBOL_EQUATION.minMs=1800
SYMBOL_EQUATION.maxMs=2800
SYMBOL_EQUATION.enabled=true

UNSCRAMBLE_TEXT.minMs=1800
UNSCRAMBLE_TEXT.maxMs=2800
UNSCRAMBLE_TEXT.enabled=true

TEXT_GAP.minMs=1800
TEXT_GAP.maxMs=2800
TEXT_GAP.enabled=false

HOVER_TEXT.minMs=1800
HOVER_TEXT.maxMs=2800
HOVER_TEXT.enabled=true

CLICK_FAST.minMs=0
CLICK_FAST.maxMs=250
CLICK_FAST.enabled=true

CRAFT.minMs=0
CRAFT.maxMs=0
CRAFT.enabled=false

UNKNOWN_SPEED_GAME.minMs=1800
UNKNOWN_SPEED_GAME.maxMs=2800
UNKNOWN_SPEED_GAME.enabled=false
```

Les valeurs sont relues a chaque detection de jeu. Il est donc possible de modifier le fichier pendant que Minecraft tourne.
Les types desactives restent detectes et affiches dans la console web, mais leurs reponses ne sont pas envoyees dans le chat.

## GUI de timings

La GUI s'ouvre avec :

```text
F7
```

Elle affiche un tableau avec :

| Colonne | Description |
| --- | --- |
| Mode | Type de jeu |
| Min ms | Delai minimum |
| Max ms | Delai maximum |
| Envoi | Active/desactive l'envoi automatique |

Le bouton `Sauvegarder` ecrit les valeurs dans :

```text
config/chatrawjson-timings.properties
```

Les valeurs doivent etre des entiers en millisecondes.

Si une valeur n'est pas valide, la GUI affiche une erreur et ne sauvegarde pas.

## Dictionnaire anagrammes

Le mode `UNSCRAMBLE_TEXT` utilise :

```text
config/chatrawjson-dictionary.txt
```

Format :

```text
Lanterne
Livre
Pelle
Pioche
Hache
Torche
```

Un mot par ligne.

Les lignes commencant par `#` sont ignorees.

## Fichiers principaux

```text
src/main/java/fr/chatrawjson/ChatJsonConsole.java
src/main/java/fr/chatrawjson/ChatRawJsonMod.java
src/main/java/fr/chatrawjson/mixin/ChatComponentMixin.java
src/main/java/fr/chatrawjson/mixin/GuiMixin.java
src/main/java/fr/chatrawjson/mixin/KeyboardHandlerMixin.java
src/main/resources/chatrawjson.mixins.json
src/main/resources/META-INF/mods.toml
build.gradle
gradle.properties
```

## Build

```powershell
.\gradlew.bat build
```

JAR genere :

```text
build/libs/chatrawjson-1.0.0.jar
```
