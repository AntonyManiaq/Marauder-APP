#!/usr/bin/env bash
# ─────────────────────────────────────────────────────────────────────────────
#  Marauder APP → GitHub
#
#  Что делает (можно запускать сколько угодно раз):
#    1. создаёт на GitHub репозиторий  AntonyManiaq/Marauder-APP  (если его нет);
#    2. кладёт туда исходный код из этой папки (git commit + git push);
#    3. ставит метку версии (v12.5.1);
#    4. если рядом найдены готовые пакеты (APK, EXE, ZIP) — создаёт Release
#       и загружает их туда.
#
#  Запуск на телефоне (Termux):
#      pkg install -y git curl unzip
#      termux-setup-storage
#      cd ~ && unzip -o ~/storage/downloads/Marauder-APP-github.zip
#      cd Marauder-APP && bash git-publish.sh
#
#  Скрипт спросит токен GitHub. Токен нигде не сохраняется.
#  Где взять:  https://github.com/settings/tokens/new
#              (classic) → галочка «repo» → Generate token
#
#  Позже, после правок:   bash git-publish.sh "что изменилось"
# ─────────────────────────────────────────────────────────────────────────────
set -u

GH_USER="${GH_USER:-AntonyManiaq}"
GH_EMAIL="${GH_EMAIL:-Obrazcoff.anton@gmail.com}"
GH_REPO="${GH_REPO:-Marauder-APP}"
GH_DESC="${GH_DESC:-Marauder APP — DJ-приложение: микшер и две деки (Windows, macOS, Android)}"

# адреса GitHub (меняются только в проверке скрипта)
API="${GH_API:-https://api.github.com}"
WEB="${GH_WEB:-https://github.com}"

say()  { printf '%s\n' "$*"; }
step() { printf '\n── %s\n' "$*"; }
die()  { printf '\nОШИБКА: %s\n' "$*" >&2; exit 1; }

cd "$(dirname "$0")" || die "не могу перейти в папку скрипта"
[ -f Cargo.toml ] || die "скрипт должен лежать в папке с исходным кодом (рядом с Cargo.toml)"

for t in git curl; do
  command -v "$t" >/dev/null 2>&1 || die "нет программы «$t». В Termux:  pkg install -y git curl unzip"
done

case "$(pwd -P)" in
  /sdcard/*|/storage/*|/mnt/sdcard/*)
    die "папка лежит в общей памяти телефона — git там не работает.
Распакуйте архив в домашнюю папку Termux:
    cd ~ && unzip -o ~/storage/downloads/Marauder-APP-github.zip
    cd Marauder-APP && bash git-publish.sh" ;;
esac

VER="$(sed -n 's/^version *= *"\(.*\)".*/\1/p' Cargo.toml | head -1)"
[ -n "$VER" ] || die "не нашёл номер версии в Cargo.toml"
TAG="v$VER"
MSG="${1:-}"

BODY="$(mktemp)" || die "не могу создать временный файл"
trap 'rm -f "$BODY"' EXIT

# ── токен ────────────────────────────────────────────────────────────────────
if [ -z "${GH_TOKEN:-}" ]; then
  say "Нужен токен GitHub (classic, с правом «repo»):"
  say "  $WEB/settings/tokens/new"
  printf 'Вставьте токен и нажмите Enter (он не будет виден): '
  IFS= read -r -s GH_TOKEN || true
  printf '\n'
fi
GH_TOKEN="$(printf '%s' "${GH_TOKEN:-}" | tr -d ' \r\n\t')"
[ -n "$GH_TOKEN" ] || die "токен пустой"

# запрос к GitHub: api МЕТОД АДРЕС [JSON]  →  код ответа в CODE, ответ в файле $BODY
# (токен передаётся curl через стандартный ввод, а не в командной строке)
api() {
  local method="$1" url="$2" data="${3:-}"
  local args=(-sS -m 90 -o "$BODY" -w '%{http_code}' -X "$method" -K -
              -H "Accept: application/vnd.github+json" -H "X-GitHub-Api-Version: 2022-11-28")
  [ -n "$data" ] && args+=(-H "Content-Type: application/json" --data-binary "$data")
  : > "$BODY"
  CODE="$(curl "${args[@]}" "$url" <<<"header = \"Authorization: Bearer $GH_TOKEN\"")" || CODE=000
}
# значение строкового поля из ответа
field() { grep -o "\"$1\": *\"[^\"]*\"" "$BODY" | head -1 | sed 's/^[^:]*: *"//; s/"$//'; }
# текст → содержимое строки JSON
json_text() { tr -d '\r' | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/	/\\t/g' | sed -e ':a' -e 'N' -e '$!ba' -e 's/\n/\\n/g'; }

step "Проверяю токен"
api GET "$API/user"
case "$CODE" in
  200) ;;
  401) die "GitHub не принял токен (ответ 401). Проверьте, что он скопирован целиком и не просрочен." ;;
  000) die "нет связи с GitHub. Проверьте интернет." ;;
  *)   die "GitHub ответил $CODE: $(field message)" ;;
esac
GH_LOGIN="$(field login)"
[ -n "$GH_LOGIN" ] || die "не понял ответ GitHub на проверку токена"
say "Вход: $GH_LOGIN"
if [ "$GH_LOGIN" != "$GH_USER" ]; then
  say "Внимание: токен принадлежит «$GH_LOGIN», а не «$GH_USER». Работаю с аккаунтом «$GH_LOGIN»."
  GH_USER="$GH_LOGIN"
fi
REPO_URL="$WEB/$GH_USER/$GH_REPO"

# ── репозиторий на GitHub ────────────────────────────────────────────────────
step "Репозиторий $GH_USER/$GH_REPO"
api GET "$API/repos/$GH_USER/$GH_REPO"
case "$CODE" in
  200) say "Уже есть." ;;
  404)
    PRIV="${GH_PRIVATE:-}"
    if [ -z "$PRIV" ]; then
      say "Репозитория ещё нет. Каким его сделать?"
      say "  1 — закрытый (видите только вы; открыть можно потом в настройках)"
      say "  2 — открытый (виден всем)"
      printf 'Ваш выбор [1]: '
      read -r a || a=""
      case "$a" in 2) PRIV=false ;; *) PRIV=true ;; esac
    fi
    api POST "$API/user/repos" \
      "{\"name\":\"$GH_REPO\",\"description\":\"$(printf '%s' "$GH_DESC" | json_text)\",\"private\":$PRIV,\"has_wiki\":false,\"auto_init\":false}"
    case "$CODE" in
      201) say "Создан ($([ "$PRIV" = true ] && echo закрытый || echo открытый))." ;;
      403|404) die "у токена нет права создавать репозитории (нужна галочка «repo»). Ответ $CODE: $(field message)" ;;
      *)   die "не удалось создать репозиторий. Ответ $CODE: $(field message)" ;;
    esac ;;
  *) die "GitHub ответил $CODE: $(field message)" ;;
esac

# ── git: запись изменений ────────────────────────────────────────────────────
step "Записываю изменения (git commit)"
export GH_TOKEN GH_LOGIN GIT_TERMINAL_PROMPT=0
# git с токеном: токен берётся из переменной и не попадает ни в адрес, ни в настройки
gitp() {
  git -c credential.helper= \
      -c credential.helper='!f() { test "$1" = get && printf "username=%s\npassword=%s\n" "$GH_LOGIN" "$GH_TOKEN"; }; f' "$@"
}

if [ ! -d .git ]; then
  git init -q . || die "git init не сработал"
  git symbolic-ref HEAD refs/heads/main
fi
git config user.name  "$GH_USER"
git config user.email "$GH_EMAIL"
git config core.autocrlf false
git remote remove origin 2>/dev/null || true
git remote add origin "$REPO_URL.git"

git add -A || die "git add не сработал"
if git diff --cached --quiet 2>/dev/null && git rev-parse -q --verify HEAD >/dev/null; then
  say "Изменений нет — новая запись не нужна."
else
  if [ -z "$MSG" ]; then
    if git rev-parse -q --verify HEAD >/dev/null; then MSG="Обновление $(date '+%Y-%m-%d %H:%M')"; else MSG="Marauder APP $VER"; fi
  fi
  git commit -q -m "$MSG" || die "git commit не сработал"
  say "Записано: $MSG ($(git ls-files | wc -l | tr -d ' ') файлов)"
fi
git branch -M main

# ── git: отправка ────────────────────────────────────────────────────────────
step "Отправляю на GitHub (git push)"
if ! gitp push -u origin main; then
  die "git push не прошёл.
Если в репозитории на GitHub уже лежит что-то другое (например, README, созданный на сайте),
сначала заберите это к себе и повторите:
    git pull --no-rebase --allow-unrelated-histories origin main
    bash git-publish.sh
(git спросит имя и пароль: имя — $GH_USER, пароль — тот же токен).
Если ошибка про права — у токена нет галочки «repo»."
fi

if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  say "Метка $TAG уже стоит."
else
  git tag -a "$TAG" -m "Marauder APP $VER" || die "не удалось поставить метку $TAG"
  say "Поставлена метка $TAG."
fi
gitp push -q origin "refs/tags/$TAG" || say "Внимание: метку $TAG отправить не удалось (на GitHub уже есть другая с тем же именем?)."

# ── Release с готовыми пакетами ──────────────────────────────────────────────
step "Готовые пакеты (Release $TAG)"
NAMES="DJM800-$VER-Android.apk DJM800-$VER-Setup-x64.exe DJM800-$VER-Portable-x64.zip DJM800-$VER-macOS-arm64.zip DJM800-$VER-macOS-x64.zip SHA256.txt"
PKG=""
for d in "${PKG_DIR:-}" "./release" "../DJM800-$VER" ".." \
         "$HOME/storage/downloads/DJM800-$VER" "$HOME/storage/downloads" \
         "$HOME/Downloads/DJM800-$VER" "$HOME/Downloads" "/sdcard/Download/DJM800-$VER" "/sdcard/Download"; do
  [ -n "$d" ] || continue
  for n in $NAMES; do
    [ "$n" = SHA256.txt ] && continue
    if [ -f "$d/$n" ]; then PKG="$d"; break 2; fi
  done
done

if [ -z "$PKG" ]; then
  say "Пакеты версии $VER не найдены — Release не создаю (исходный код уже на GitHub)."
  say "Чтобы добавить их: скачайте файлы DJM800-$VER-… в папку «Загрузки» телефона"
  say "и запустите скрипт ещё раз. Или укажите папку:  PKG_DIR=/путь bash git-publish.sh"
else
  say "Пакеты: $PKG"
  api GET "$API/repos/$GH_USER/$GH_REPO/releases/tags/$TAG"
  if [ "$CODE" = 404 ]; then
    NOTES="Marauder APP $VER — Windows, macOS, Android."
    for f in "$PKG"/*"$VER".txt; do
      [ -f "$f" ] && NOTES="$(cat "$f")" && break
    done
    api POST "$API/repos/$GH_USER/$GH_REPO/releases" \
      "{\"tag_name\":\"$TAG\",\"name\":\"Marauder APP $VER\",\"body\":\"$(printf '%s' "$NOTES" | json_text)\"}"
    [ "$CODE" = 201 ] || die "не удалось создать Release. Ответ $CODE: $(field message)"
    say "Release создан."
  elif [ "$CODE" = 200 ]; then
    say "Release уже есть — добавляю недостающие файлы."
  else
    die "GitHub ответил $CODE: $(field message)"
  fi
  UP="$(field upload_url)"; UP="${UP%%\{*}"
  [ -n "$UP" ] || die "не понял ответ GitHub (нет адреса для загрузки файлов)"
  HAVE="$(grep -o '"name": *"[^"]*"' "$BODY" | sed 's/^[^:]*: *"//; s/"$//')"

  FAILED=0
  for n in $NAMES; do
    f="$PKG/$n"
    [ -f "$f" ] || { say "  нет файла  $n — пропускаю"; continue; }
    if printf '%s\n' "$HAVE" | grep -qxF "$n"; then say "  уже есть   $n"; continue; fi
    say "  загружаю   $n ($(( ($(wc -c < "$f") + 524288) / 1048576 )) МБ)"
    CODE="$(curl -# -m 3600 -o "$BODY" -w '%{http_code}' -X POST -K - \
              -H "Accept: application/vnd.github+json" -H "Content-Type: application/octet-stream" \
              --data-binary "@$f" "$UP?name=$n" <<<"header = \"Authorization: Bearer $GH_TOKEN\"")" || CODE=000
    case "$CODE" in
      201) ;;
      422) say "             уже был на GitHub" ;;
      *)   say "             НЕ ЗАГРУЖЕН (ответ $CODE: $(field message))"; FAILED=1 ;;
    esac
  done
  [ "$FAILED" = 0 ] || die "часть файлов не загрузилась. Запустите скрипт ещё раз — загруженное повторяться не будет."
  say "Пакеты: $REPO_URL/releases/tag/$TAG"
fi

step "Готово"
say "Код:  $REPO_URL"
