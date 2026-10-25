# Salon

Un écran d'accueil pour la télé du salon, façon Apple TV. Une grande photo occupe tout l'écran et change toute seule toutes les trois minutes, en fondu. En bas, un dock en verre dépoli porte les applis favorites : celle qui est sélectionnée grandit, s'élève avec une ombre et affiche son nom dessous. Juste en dessous, une pilule par prise HDMI et une pour l'antenne. En haut, l'heure, la date, « Toutes les applis » et « Paramètres ». Rien d'autre : pas de bandes-annonces qui démarrent seules, pas de recommandations, pas de pub.

Tout tient dans un seul fichier Java, sans dépendance. Pour rester fluide sur la petite puce de la Hisense, Salon prépare une seule image par appli à la bonne taille, floute chaque photo une fois pour toutes au lieu de le faire en direct, et rend la mémoire des photos dès que Netflix ou une autre appli passe devant.

## Les photos

Sans rien faire de plus, Salon affiche la photo du jour de Bing : paysages, animaux, coins du monde. Il garde les dix dernières et indique discrètement le lieu en bas à gauche. C'est le seul moment où il se connecte à internet, quelques fois par jour au plus.

Pour mettre vos propres photos, il suffit d'un dossier `photos/` à la racine du projet au moment de lancer le script décrit plus bas. Il les envoie sur la télé, et dès qu'il y en a, Salon les utilise à la place de Bing et ne se connecte plus du tout. Le nom du fichier sert de légende : « Lacanau, août 2025.jpg » s'affiche « Lacanau, août 2025 », tandis que les noms d'appareil photo du genre IMG_1234 n'affichent rien. Les photos prises à l'horizontale rendent le mieux, puisqu'elles sont recadrées pour remplir l'écran.

## Ranger le dock

Un appui long sur OK ouvre un petit menu. « Déplacer » fait passer la tuile en mode rangement, avec un liseré orange : gauche et droite la font glisser, OK valide. « Retirer du dock » l'enlève ; elle reste dans Toutes les applis, où le même appui long permet de la remettre. Sur une pilule HDMI, « Masquer cette source » cache une prise dont on ne se sert pas. Tout en bas de Toutes les applis, « Réinitialiser l'accueil » remet tout comme au premier jour.

## Obtenir l'APK

Le plus simple est de laisser GitHub compiler. Crée un dépôt privé (privé, parce que la clé de signature voyage dans le dossier `keystore`) et pousse le projet :

```
git init
git add .
git commit -m "Salon"
git branch -M main
git remote add origin https://github.com/TON-COMPTE/salon.git
git push -u origin main
```

L'onglet Actions lance la compilation à chaque push, compte trois ou quatre minutes la première fois. Quand la pastille est verte, ouvre le run, télécharge l'artefact `salon-apk`, dézippe-le et pose `salon.apk` à la racine du projet. Si la pastille est rouge, copie-moi la fin du log.

## Tout faire d'un coup

Le script `outils/tele.sh` prépare la télé de bout en bout. Il te demande ton avis avant chaque changement et vérifie chaque étape par une capture de l'écran de la télé.

Côté télé, il faut d'abord activer le débogage. Va dans Paramètres › Préférences de l'appareil › À propos et appuie sept fois sur « Build Android TV ». Active ensuite « Débogage USB » dans les Options pour les développeurs qui viennent d'apparaître.

Côté ordi, il faut `adb`, fourni avec les platform-tools d'Android. Sur Mac, c'est `brew install --cask android-platform-tools` ; sur Linux, `sudo apt install adb` ; sur Windows, le zip de developer.android.com, avec Git Bash pour lancer le script. Ensuite, depuis le dossier du projet :

```
./outils/tele.sh
```

Le script commence par trouver la télé. Il essaie 192.168.1.16, la cherche sur le Wi-Fi si besoin, et te demande l'adresse en dernier recours (elle s'affiche dans À propos › État). La première fois, la télé demande d'autoriser l'ordinateur : coche « Toujours autoriser ».

Avant de toucher à quoi que ce soit, il range dans `outils/sauvegarde-…/` la liste complète des applis, celles qui étaient déjà désactivées, l'accueil d'origine, les réglages d'animation et une première capture.

Vient ensuite le nettoyage, avec une question par appli présente sur la télé. Il propose de couper ce qui tourne pour rien : les recommandations et le Mode Ambiant de Google, l'envoi de rapports, et les applis du fabricant dont le nom évoque pub ou mesure d'audience. Ce qu'elle utilise peut-être (Chromecast, recherche vocale, YouTube, Prime Video) est proposé avec « non » par défaut. Tout passe par une désactivation, jamais par une désinstallation, et les paquets vitaux du système ne sont jamais proposés.

Il propose ensuite de diviser par deux la durée des animations. Puis il installe Salon, envoie tes photos s'il trouve le dossier, et ouvre Salon pour que tu testes les HDMI. Ce n'est qu'après ton feu vert qu'il met l'ancien accueil en pause et fait de Salon l'écran d'accueil.

À chaque changement, il écrit la commande inverse dans `restaurer.sh`, rangé dans le dossier de sauvegarde. Même si le script s'arrête en route, ce fichier annule exactement ce qui a été fait, et rien d'autre : il réactive ce qui a été coupé, remet chaque réglage à sa valeur d'origine et rend son accueil à la télé.

```
./outils/sauvegarde-…/restaurer.sh
```

Tu peux m'envoyer les captures et `applis-toutes.txt` : on fera une seconde passe, plus précise, sur les applis Hisense. Pour une nouvelle version de Salon plus tard, `adb install -r salon.apk` suffit, même quand Salon est déjà l'accueil.

## Si une source HDMI ne bascule pas

Salon demande à l'appli TV du système d'afficher l'entrée choisie. C'est la méthode standard d'Android TV, mais chaque fabricant l'implémente à sa façon. Si une pilule ne bascule pas, ou ouvre la mauvaise entrée, décris-moi ce qui se passe : il existe d'autres façons de faire. Le bouton Source de la télécommande continue de marcher dans tous les cas.

## Retoucher

Tout se trouve dans `app/src/main/java/fr/mathis/salon/HomeActivity.java`. La liste des plateformes épinglées au premier lancement, le rythme des photos (`ROTATION_MS`) et la palette sont en haut du fichier.
