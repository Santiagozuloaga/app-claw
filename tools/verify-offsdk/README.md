# Verificación fuera del SDK de Android

Arnés que compila y ejecuta de verdad las fuentes Kotlin del módulo `app` en una máquina sin
Android SDK, usando el `kotlinc` y el JBR que trae IntelliJ, `stubs` funcionales de Android y un
servidor Ollama falso (`com.sun.net.httpserver`).

- `compile.sh` lista explícitamente los ficheros del proyecto que se compilan: si algo no
  compila, el arnés falla.
- `run.sh verify.<Clase>Kt` ejecuta una batería de asserts `PASS/FAIL` sobre el código real.
- `stub/` sustituye APIs de Android con comportamiento real (SharedPreferences en memoria
  persistente entre instancias, ActivityManager/BatteryManager inyectables, ficheros temporales).
- `libs/` NO está en el repositorio: hacen falta `kotlin-stdlib`, `kotlinx-coroutines-core-jvm`,
  `kotlinx-serialization-{core,json}-jvm`, `okhttp-4.12.0` y `okio-jvm` (mismas versiones que
  `app/build.gradle.kts`). Para `verify.VerifyProjectTestsKt` añades `junit-4.13.2.jar` y
  `hamcrest-core-1.3.jar`, que es lo que permite ejecutar el JUnit del propio proyecto sin Gradle.

La compilación general enumera **48 arneses** (47 `Verify*` + `VerificarMotor`);
`VerifyMobileActionReal.kt` se compila aparte con
`verify-mobile-action-real.sh` para ejecutar el motor de acciones real, no su stub. La última
corrida, del 2026-12-18, produjo **712 clases**, **1563 PASS, 0 FAIL y 3 SKIP** en 48/48 procesos.
Los resultados detallados están en
`docs/BITACORA_2026-11-11.md`. Las pruebas de no-vacuidad sabotean la conducta cubierta,
recompilan, exigen el FAIL exacto y restauran desde una copia antes de reconfirmar el PASS.

## Misiones con contrato

- `verify.VerifyPresetsGratis` comprueba los presets de proveedores con tier gratuito (Gemini,
  NVIDIA, Groq y OpenRouter): el catálogo, la regla de rutas `/v1` frente a bases ya versionadas,
  los errores 401 y 429 del proveedor, la retirada de la clave al cambiar de origen, la sonda por
  la ruta del catálogo y la persistencia cifrada. Todo el tráfico va a un servidor falso en
  `127.0.0.1`: **no abre cuentas, no pide claves y no contacta con los proveedores reales**.
- `verify.VerifyMissionRunner` ejecuta el orquestador real (`core/mission/MissionRunner`) con
  dobles: permisos de host y herramienta, fallo de proveedor o trabajador, evidencia con SHA-256
  y rollback.
- `verify.VerifyMissionV0` es la misión de verdad: SAGE → Cortana → evidencia. Sin SAGE, Ollama o
  el checkout de Cortana montados **no se simula nada**: la suite imprime `SKIP` y explica qué
  falta. `run-mission-v0.sh` prepara el entorno (`prepare-cortana-deps.py` reconstruye los módulos
  de Python con nombres planos) y lanza la misión real.
- El comando de consola `/mision <contrato JSON>` de la app ejecuta ese mismo orquestador con el
  runtime y el motor de acciones reales; los criterios de aceptación tienen que usar el
  vocabulario medible (`accion_ejecutada`, `artefacto_escrito`,
  `plan_del_modelo_en_el_artefacto`).

Lo que este arnés **no** puede probar: nada que dependa de Compose (pantallas renderizadas) ni de un
dispositivo. Desde 2026-10-12 hay además un build Android real: `gradlew` + wrapper versionados,
JDK 17 y SDK 35 fuera del control de versiones (`local.properties` está ignorado).
`./gradlew :app:assembleDebug` compila las pantallas que el arnés JVM no toca. Ver
`docs/BUILD_ANDROID.md`.

## Qué árbol audita cada arnés

Los arneses que leen ficheros de la app (manifiesto, `network_security_config.xml`, fuentes)
resuelven el árbol **desde la ubicación de su propia clase**, no desde una ruta absoluta ni desde
el directorio de trabajo, y **imprimen en la salida cuál están validando**. Además exigen que ese
árbol sea el versionado (`tools/verify-offsdk` dentro de él): si alguien apunta el arnés a una
copia homónima de otra carpeta, sale un FAIL en vez de un PASS silencioso.

Esto no es teórico. El 2026-12-18 `VerifyNetSec` apuntaba por ruta absoluta a la copia rancia del
árbol de trabajo (`…\4f98c400\app-claw-main`, 69 ficheros divergentes bajo `app/` y un manifiesto
con 21 permisos retirados) y su PASS describía ese manifiesto, no el que se empaqueta. Corregido y
probado con sabotaje: apuntando al espejo da **1 FAIL**; restaurado, **0 FAIL**.
