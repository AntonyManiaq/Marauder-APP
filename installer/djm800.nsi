; Установщик DJM-800 DJ App (NSIS 3, Unicode).  Сборка: tools/build_installer.sh
; Ставит программу в профиль пользователя — права администратора не нужны.
Unicode true
SetCompressor /SOLID lzma
SetCompressorDictSize 32
RequestExecutionLevel user
ManifestDPIAware true

!ifndef SRC
  !error "укажите папку с готовой программой: /DSRC=..."
!endif
!ifndef OUT
  !define OUT "DJM800-Setup-x64.exe"
!endif
!ifndef VERSION
  !define VERSION "15.3.0-browser-alpha.1"
!endif
; 15.3: the version resource of Windows wants four numbers; test builds carry a label (15.3.0-browser-alpha.1)
!ifndef VERNUM
  !define VERNUM "15.3.0.1"
!endif
!define APP      "DJM-800 DJ App"
!define APPDIR   "DJM800 DJ App"
!define EXE      "DJM800.exe"
!define UNKEY    "Software\Microsoft\Windows\CurrentVersion\Uninstall\DJM800-DJ-App"
!define MUTEX    "Local\DJM800-DJ-App-single-instance"

Name "${APP} ${VERSION}"
OutFile "${OUT}"
InstallDir "$LOCALAPPDATA\Programs\${APPDIR}"
InstallDirRegKey HKCU "Software\DJM800-DJ-App" "InstallDir"
BrandingText "${APP} ${VERSION}"
ShowInstDetails nevershow
ShowUninstDetails nevershow

VIProductVersion "${VERNUM}"
VIAddVersionKey /LANG=1049 "ProductName" "${APP}"
VIAddVersionKey /LANG=1049 "FileDescription" "Установка ${APP}"
VIAddVersionKey /LANG=1049 "FileVersion" "${VERSION}"
VIAddVersionKey /LANG=1049 "ProductVersion" "${VERSION}"
VIAddVersionKey /LANG=1049 "LegalCopyright" "Свободная программа. Не связана с Pioneer DJ / AlphaTheta."

!include "MUI2.nsh"
!include "x64.nsh"
!include "WinVer.nsh"
!include "FileFunc.nsh"
!include "nsDialogs.nsh"

!define MUI_ICON   "..\res\djm800.ico"
!define MUI_UNICON "..\res\djm800.ico"
!define MUI_WELCOMEFINISHPAGE_BITMAP   "side.bmp"
!define MUI_UNWELCOMEFINISHPAGE_BITMAP "side.bmp"
!define MUI_HEADERIMAGE
!define MUI_HEADERIMAGE_BITMAP "header.bmp"
!define MUI_HEADERIMAGE_RIGHT
!define MUI_ABORTWARNING

!define MUI_WELCOMEPAGE_TITLE "Установка ${APP} ${VERSION}"
!define MUI_WELCOMEPAGE_TEXT  "Микшер DJM-800 и две деки CDJ-1000MK3 для Windows.$\r$\n$\r$\nБудет установлено всё необходимое: звуковой движок, окно программы и встроенная среда Java — отдельно ставить Java или браузер не нужно.$\r$\n$\r$\nПрава администратора не требуются: программа ставится в ваш профиль.$\r$\n$\r$\nНажмите «Далее»."
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\${EXE}"
!define MUI_FINISHPAGE_RUN_TEXT "Запустить ${APP}"
!define MUI_FINISHPAGE_SHOWREADME "$INSTDIR\README.txt"
!define MUI_FINISHPAGE_SHOWREADME_TEXT "Открыть описание (README)"
!define MUI_FINISHPAGE_SHOWREADME_NOTCHECKED
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
UninstPage custom un.AskData un.AskDataLeave
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "Russian"

; ---------------------------------------------------------------- проверки
!macro CheckRunning UN
Function ${UN}CheckRunning
  again:
  System::Call 'kernel32::OpenMutexW(i 0x00100000, i 0, w "${MUTEX}") p .r0'
  StrCmp $0 0 free
    System::Call 'kernel32::CloseHandle(p r0)'
    MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "${APP} сейчас запущена.$\r$\nЗакройте программу и нажмите «Повтор»." IDRETRY again
    Abort
  free:
FunctionEnd
!macroend
!insertmacro CheckRunning ""
!insertmacro CheckRunning "un."

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_OK|MB_ICONSTOP "Программе нужна 64-разрядная Windows 10 или 11."
    Abort
  ${EndIf}
  ${IfNot} ${AtLeastWin10}
    MessageBox MB_OK|MB_ICONSTOP "Программе нужна Windows 10 или 11."
    Abort
  ${EndIf}
  Call CheckRunning
FunctionEnd

; ---------------------------------------------------------------- установка
Section "Программа" SecMain
  SectionIn RO
  Call CheckRunning
  SetShellVarContext current
  ; старая версия: убрать её файлы (настройки и записи лежат в других папках)
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\app"
  SetOutPath "$INSTDIR"
  File "${SRC}\${EXE}"
  File "${SRC}\libportaudio64bit-asio.dll"
  File "${SRC}\README.txt"
  File "${SRC}\LICENSES.txt"
  SetOutPath "$INSTDIR\app"
  File "${SRC}\app\djm800.jar"
  SetOutPath "$INSTDIR\runtime"
  File /r "${SRC}\runtime\*.*"
  SetOutPath "$INSTDIR"
  WriteUninstaller "$INSTDIR\Uninstall.exe"

  WriteRegStr HKCU "Software\DJM800-DJ-App" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "${UNKEY}" "DisplayName" "${APP}"
  WriteRegStr HKCU "${UNKEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNKEY}" "Publisher" "${APP}"
  WriteRegStr HKCU "${UNKEY}" "DisplayIcon" "$INSTDIR\${EXE},0"
  WriteRegStr HKCU "${UNKEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNKEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKCU "${UNKEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKCU "${UNKEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNKEY}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKCU "${UNKEY}" "EstimatedSize" "$0"
SectionEnd

Section "Ярлык в меню «Пуск»" SecStart
  SetShellVarContext current
  CreateDirectory "$SMPROGRAMS\${APP}"
  CreateShortCut "$SMPROGRAMS\${APP}\${APP}.lnk" "$INSTDIR\${EXE}" "" "$INSTDIR\${EXE}" 0
  CreateShortCut "$SMPROGRAMS\${APP}\Описание (README).lnk" "$INSTDIR\README.txt"
  CreateShortCut "$SMPROGRAMS\${APP}\Удалить ${APP}.lnk" "$INSTDIR\Uninstall.exe"
SectionEnd

Section "Ярлык на рабочем столе" SecDesk
  SetShellVarContext current
  CreateShortCut "$DESKTOP\${APP}.lnk" "$INSTDIR\${EXE}" "" "$INSTDIR\${EXE}" 0
SectionEnd

LangString D_Main  ${LANG_RUSSIAN} "Звуковой движок (DJM800.exe), окно программы и встроенная среда Java. Около 55 МБ."
LangString D_Start ${LANG_RUSSIAN} "Папка «${APP}» в меню «Пуск»: программа, описание, удаление."
LangString D_Desk  ${LANG_RUSSIAN} "Ярлык программы на рабочем столе."
!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecMain}  $(D_Main)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecStart} $(D_Start)
  !insertmacro MUI_DESCRIPTION_TEXT ${SecDesk}  $(D_Desk)
!insertmacro MUI_FUNCTION_DESCRIPTION_END

; ---------------------------------------------------------------- удаление
Var DelData
Var DelBox

Function un.onInit
  Call un.CheckRunning
FunctionEnd

Function un.AskData
  !insertmacro MUI_HEADER_TEXT "Настройки программы" "Что сделать с вашими настройками"
  nsDialogs::Create 1018
  Pop $0
  ${NSD_CreateLabel} 0 0 100% 36u "Настройки звука, MIDI- и клавиатурные привязки хранятся отдельно от программы, в папке$\r$\n$LOCALAPPDATA\DJM800"
  Pop $0
  ${NSD_CreateCheckBox} 0 44u 100% 12u "Удалить и мои настройки и привязки"
  Pop $DelBox
  ${NSD_CreateLabel} 0 66u 100% 30u "Записи миксов в папке «Музыка\DJM800 Recordings» не удаляются никогда."
  Pop $0
  nsDialogs::Show
FunctionEnd

Function un.AskDataLeave
  ${NSD_GetState} $DelBox $DelData
FunctionEnd

Section "Uninstall"
  SetShellVarContext current
  Call un.CheckRunning
  Delete "$INSTDIR\${EXE}"
  Delete "$INSTDIR\libportaudio64bit-asio.dll"
  Delete "$INSTDIR\README.txt"
  Delete "$INSTDIR\LICENSES.txt"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\${APP}\${APP}.lnk"
  Delete "$SMPROGRAMS\${APP}\Описание (README).lnk"
  Delete "$SMPROGRAMS\${APP}\Удалить ${APP}.lnk"
  RMDir "$SMPROGRAMS\${APP}"
  Delete "$DESKTOP\${APP}.lnk"
  DeleteRegKey HKCU "${UNKEY}"
  DeleteRegKey HKCU "Software\DJM800-DJ-App"
  ${If} $DelData == ${BST_CHECKED}
    RMDir /r "$LOCALAPPDATA\DJM800"
  ${EndIf}
SectionEnd
