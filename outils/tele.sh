#!/usr/bin/env bash
# ─────────────────────────────────────────────────────────────────────────────
#  Salon : préparer la télé en une fois.
#
#  1. trouve la télé sur le Wi-Fi et s'y connecte en ADB
#  2. sauvegarde son état actuel (applis, réglages, capture d'écran)
#  3. coupe pubs, télémétrie et inutile, en demandant avant chaque fois
#     (désactivation réversible uniquement, jamais de désinstallation)
#  4. installe Salon (et tes photos, s'il y a un dossier photos/) puis en fait l'accueil
#  5. écrit au fur et à mesure un restaurer.sh qui annule tout ce qui a été fait
#
#  Chaque étape est vérifiée par une capture d'écran prise sur la télé.
#  Usage : ./tele.sh [adresse-ip-de-la-télé]
# ─────────────────────────────────────────────────────────────────────────────
set -u

IP_CONNUE="192.168.1.16"
SALON="fr.mathis.salon"
ICI="$(cd "$(dirname "$0")" && pwd)"

dire() { printf '\n\033[1m%s\033[0m\n' "$*"; }
info() { printf '   %s\n' "$*"; }

# oui "question" o|n : vrai si la réponse est oui (Entrée = réponse par défaut)
oui() {
  local defaut="${2:-n}" rep invite="[o/N]"
  [ "$defaut" = "o" ] && invite="[O/n]"
  printf '   %s %s ' "$1" "$invite"
  read -r rep || rep=""
  rep="$(printf '%s' "$rep" | tr '[:upper:]' '[:lower:]')"
  [ -z "$rep" ] && rep="$defaut"
  [ "$rep" = "o" ] || [ "$rep" = "oui" ] || [ "$rep" = "y" ]
}

tv() { adb -s "$CIBLE" "$@"; }
tv_sh() { adb -s "$CIBLE" shell "$@" 2>/dev/null | tr -d '\r'; }

N=0
capture() {  # capture nom [secondes d'attente avant]
  N=$((N + 1))
  local f
  f="$(printf '%s/%02d-%s.png' "$DOSSIER" "$N" "$1")"
  sleep "${2:-2}"
  if adb -s "$CIBLE" exec-out screencap -p > "$f" 2>/dev/null && [ -s "$f" ]; then
    info "Capture d'écran : $(basename "$f")"
  else
    rm -f "$f"
    info "(capture impossible à cette étape)"
  fi
}

annuler() { printf '%s\n' "$*" >> "$RESTAURER"; }

actif() {  # le paquet est installé et pas déjà désactivé avant notre passage
  grep -qx "$1" "$DOSSIER/applis-toutes.txt" && ! grep -qx "$1" "$DOSSIER/applis-deja-desactivees.txt"
}

# Jamais proposés, même si leur nom ressemble à quelque chose de suspect.
PROTEGES='^(android|com\.android\..*|com\.google\.android\.(gms|gsf|tvlauncher|tv|tungsten\..*|inputmethod.*|leanback\.ime|webview|packageinstaller|permissioncontroller)|com\.mediatek\..*|fr\.mathis\.salon)$'

DESACTIVEES=0
desactiver() {
  if printf '%s' "$1" | grep -Eq "$PROTEGES"; then
    info "→ paquet essentiel au système, on n'y touche pas."
    return
  fi
  if tv_sh pm disable-user --user 0 "$1" | grep -q "new state: disabled"; then
    annuler "adb -s \"\$T\" shell pm enable $1"
    DESACTIVEES=$((DESACTIVEES + 1))
    info "→ désactivée."
  else
    info "→ la télé a refusé (paquet protégé) : on laisse."
  fi
}

connecter() {  # connecter IP : vrai si la télé répond et a autorisé l'ordinateur
  local ip="$1" etat i
  adb connect "$ip:5555" >/dev/null 2>&1
  for i in $(seq 1 15); do
    etat="$(adb -s "$ip:5555" get-state 2>&1 | tr -d '\r')"
    case "$etat" in
      device) return 0 ;;
      *unauthorized*) [ "$i" = 1 ] && info "La télé demande d'autoriser cet ordinateur : coche « Toujours autoriser » et valide." ;;
      *) [ "$i" -ge 3 ] && return 1 ;;
    esac
    sleep 2
  done
  return 1
}

ip_locale() {
  ipconfig getifaddr en0 2>/dev/null && return
  ipconfig getifaddr en1 2>/dev/null && return
  hostname -I 2>/dev/null | awk '{print $1}'
}

chercher() {  # appareils du réseau local qui écoutent sur le port ADB (nécessite nmap)
  command -v nmap >/dev/null 2>&1 || return 0
  local moi
  moi="$(ip_locale)"
  [ -z "$moi" ] && return 0
  nmap -p 5555 --open -n -T4 "${moi%.*}.0/24" -oG - 2>/dev/null | awk '/5555\/open/ {print $2}'
}

command -v adb >/dev/null 2>&1 || {
  echo "adb est introuvable. Installe les platform-tools d'Android (voir le README), puis relance."
  exit 1
}

# ─── 1. Connexion ────────────────────────────────────────────────────────────
dire "1. Connexion à la télé"
CIBLE=""
IP=""
for essai in ${1:-} "$IP_CONNUE"; do
  info "Essai sur $essai…"
  if connecter "$essai"; then CIBLE="$essai:5555"; IP="$essai"; break; fi
done
if [ -z "$CIBLE" ]; then
  info "Pas de réponse : je cherche la télé sur le Wi-Fi…"
  for essai in $(chercher); do
    info "Essai sur $essai…"
    if connecter "$essai"; then CIBLE="$essai:5555"; IP="$essai"; break; fi
  done
fi
if [ -z "$CIBLE" ]; then
  info "Toujours rien. Vérifie que « Débogage USB » est activé dans les Options pour les développeurs,"
  info "puis tape l'adresse affichée dans Paramètres › Préférences de l'appareil › À propos › État."
  printf '   Adresse IP de la télé : '
  read -r essai || essai=""
  if [ -n "$essai" ] && connecter "$essai"; then CIBLE="$essai:5555"; IP="$essai"; else
    echo "Connexion impossible."
    exit 1
  fi
fi
MODELE="$(tv_sh getprop ro.product.model)"
info "Connecté à « $MODELE » ($CIBLE)."

# ─── 2. Sauvegarde ───────────────────────────────────────────────────────────
dire "2. Sauvegarde, avant de toucher à quoi que ce soit"
DOSSIER="$ICI/sauvegarde-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$DOSSIER"
tv_sh pm list packages    | sed 's/^package://' | sort > "$DOSSIER/applis-toutes.txt"
tv_sh pm list packages -s | sed 's/^package://' | sort > "$DOSSIER/applis-systeme.txt"
tv_sh pm list packages -3 | sed 's/^package://' | sort > "$DOSSIER/applis-ajoutees.txt"
tv_sh pm list packages -d | sed 's/^package://' | sort > "$DOSSIER/applis-deja-desactivees.txt"
ACCUEIL_ORIGINE="$(tv_sh cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1)"
{
  echo "Modèle : $MODELE"
  echo "Android : $(tv_sh getprop ro.build.version.release)"
  echo "Build : $(tv_sh getprop ro.build.display.id)"
  echo "Accueil d'origine : $ACCUEIL_ORIGINE"
  for cle in window_animation_scale transition_animation_scale animator_duration_scale; do
    echo "$cle = $(tv_sh settings get global "$cle")"
  done
} > "$DOSSIER/etat.txt"
info "$(wc -l < "$DOSSIER/applis-toutes.txt" | tr -d ' ') applis listées. Tout est dans $(basename "$DOSSIER")/"
capture "avant" 0

RESTAURER="$DOSSIER/restaurer.sh"
cat > "$RESTAURER" <<EOF
#!/usr/bin/env bash
# Remet la télé « $MODELE » dans l'état où elle était le $(date '+%d/%m/%Y à %H:%M').
# Usage : ./restaurer.sh [adresse-ip]
IP="\${1:-$IP}"
adb connect "\$IP:5555" >/dev/null
T="\$IP:5555"
echo "Restauration de la télé (\$T)…"
EOF
chmod +x "$RESTAURER"

# ─── 3. Nettoyage ────────────────────────────────────────────────────────────
dire "3. Nettoyage (réversible : on désactive, on ne désinstalle jamais)"
info "Une question par appli présente sur la télé. Entrée = la réponse conseillée."

# conseil|paquet|ce que c'est   (o = conseillé de couper, n = à garder si on s'en sert)
LISTE="$(cat <<'FIN'
o|com.google.android.tvrecommendations|Recommandations de l'accueil Google : vignettes et vidéos chargées en permanence, inutiles avec Salon
o|com.google.android.backdrop|Mode Ambiant de Google : l'écran de veille photos et météo, qui télécharge en fond
o|com.google.android.feedback|Envoi à Google de rapports d'utilisation et d'erreurs
o|com.google.android.play.games|Google Play Jeux
n|com.google.android.videos|Google TV : achat et location de films
n|com.google.android.apps.mediashell|Chromecast intégré : envoyer une vidéo depuis un téléphone
n|com.google.android.katniss|Recherche vocale et Assistant Google (bouton micro de la télécommande)
n|com.google.android.tv.remote.service|Télécommande virtuelle depuis l'appli Google TV du téléphone
n|com.google.android.youtube.tvmusic|YouTube Music
n|com.google.android.youtube.tv|YouTube
n|com.amazon.amazonvideo.livingroom|Prime Video
FIN
)"
while IFS='|' read -r conseil paquet description <&3; do
  [ -z "$paquet" ] && continue
  actif "$paquet" || continue
  printf '\n   %s\n   (%s)\n' "$description" "$paquet"
  if oui "Désactiver ?" "$conseil"; then desactiver "$paquet"; fi
done 3<<< "$LISTE"

# Applis du fabricant ou d'autres éditeurs dont le nom évoque pub, mesure d'audience ou recommandations.
SUSPECTS='alphonso|samba|acr|vewd|zeasn|advert|adservice|analytic|statistic|telemetry|tracking|tracker|promo|recommend|\.ads?(\.|$)'
CONNUS="$(printf '%s\n' "$LISTE" | cut -d'|' -f2)"
for paquet in $(grep -Ei "$SUSPECTS" "$DOSSIER/applis-toutes.txt" | grep -Evi "$PROTEGES"); do
  printf '%s\n' "$CONNUS" | grep -qx "$paquet" && continue
  actif "$paquet" || continue
  printf '\n   %s\n   (son nom évoque pub, mesure d’audience ou recommandations ; je ne le connais pas précisément)\n' "$paquet"
  if oui "Désactiver ?" n; then desactiver "$paquet"; fi
done
capture "apres-nettoyage"

# ─── 4. Animations ───────────────────────────────────────────────────────────
dire "4. Animations"
info "Diviser par deux la durée des animations rend toute la télé plus vive, Netflix compris."
if oui "Passer les animations à 0,5x ?" o; then
  for cle in window_animation_scale transition_animation_scale animator_duration_scale; do
    ancien="$(tv_sh settings get global "$cle")"
    tv_sh settings put global "$cle" 0.5 >/dev/null
    if [ -z "$ancien" ] || [ "$ancien" = "null" ]; then
      annuler "adb -s \"\$T\" shell settings delete global $cle"
    else
      annuler "adb -s \"\$T\" shell settings put global $cle $ancien"
    fi
  done
  info "→ fait."
fi

# ─── 5. Salon ────────────────────────────────────────────────────────────────
dire "5. Salon"
APK=""
for f in "$ICI/salon.apk" "./salon.apk" "$ICI/../salon.apk"; do
  if [ -f "$f" ]; then APK="$f"; break; fi
done
if [ -z "$APK" ]; then
  info "salon.apk introuvable à côté du script : je passe l'installation."
  info "Récupère-le depuis GitHub Actions, pose-le dans ce dossier et relance."
else
  DEJA=0
  tv_sh pm path "$SALON" | grep -q "package:" && DEJA=1
  info "Installation de $(basename "$APK")…"
  if tv install -r "$APK" 2>&1 | grep -q "Success"; then
    if [ "$DEJA" = 0 ]; then
      annuler "# Pour supprimer aussi Salon, enlève le # de la ligne suivante :"
      annuler "# adb -s \"\$T\" uninstall $SALON"
    fi
    tv_sh am start -n "$SALON/.HomeActivity" >/dev/null

    PHOTOS=""
    for d in "$ICI/photos" "./photos"; do
      if [ -d "$d" ]; then PHOTOS="$d"; break; fi
    done
    if [ -n "$PHOTOS" ]; then
      info "Envoi de tes photos ($(ls "$PHOTOS" | wc -l | tr -d ' ') fichiers) sur la télé…"
      sleep 3   # le temps que Salon crée son dossier
      tv push "$PHOTOS/." "/sdcard/Android/data/$SALON/files/fonds/" >/dev/null 2>&1 \
        && info "→ elles remplacent les photos du jour de Bing." \
        || info "→ l'envoi a échoué, les photos du jour de Bing restent utilisées."
    fi

    capture "salon-ouvert" 5
    info "Salon est ouvert sur la télé. Teste les applis et surtout les sources HDMI."
    if oui "Les sources HDMI basculent bien, et tu veux faire de Salon l'écran d'accueil ?" n; then
      PAQUET_ORIGINE="${ACCUEIL_ORIGINE%%/*}"
      if [ -n "$PAQUET_ORIGINE" ] && [ "$PAQUET_ORIGINE" != "$SALON" ] && [ "$PAQUET_ORIGINE" != "android" ] \
         && actif "$PAQUET_ORIGINE"; then
        if tv_sh pm disable-user --user 0 "$PAQUET_ORIGINE" | grep -q "new state: disabled"; then
          annuler "adb -s \"\$T\" shell pm enable $PAQUET_ORIGINE"
          annuler "adb -s \"\$T\" shell cmd package set-home-activity $ACCUEIL_ORIGINE"
          info "→ ancien accueil ($PAQUET_ORIGINE) mis en pause."
        else
          info "→ la télé refuse de mettre l'ancien accueil en pause."
        fi
      fi
      tv_sh cmd package set-home-activity "$SALON/.HomeActivity" >/dev/null
      tv_sh input keyevent KEYCODE_HOME
      capture "nouvel-accueil" 5
    fi
  else
    info "L'installation a échoué. Pour voir l'erreur : adb -s $CIBLE install -r \"$APK\""
  fi
fi

annuler 'adb -s "$T" shell input keyevent KEYCODE_HOME'
annuler 'echo "Terminé : la télé est revenue à son état de départ."'

dire "C'est fini."
info "Applis désactivées : $DESACTIVEES"
info "Sauvegarde, captures et liste complète des applis : $DOSSIER"
info "Pour tout annuler : $RESTAURER"
info "Envoie-moi les captures et applis-toutes.txt si tu veux qu'on vérifie ensemble."
