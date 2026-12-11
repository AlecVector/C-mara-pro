# Cámara Pro (Android 10 o superior)

## Obtener el APK con GitHub (sin instalar nada)
1. Descomprime el ZIP en un computador.
2. Crea una cuenta en github.com y un repositorio nuevo.
3. En "uploading an existing file", arrastra el CONTENIDO de la carpeta CamaraPro y confirma.
4. Revisa que exista `.github/workflows/build.yml` en el repositorio. Es una carpeta oculta y a veces no se sube.
   Si falta: "Add file" > "Create new file", escribe `.github/workflows/build.yml` como nombre y pega su contenido.
5. Pestaña "Actions" > "Compilar APK" > espera la marca verde.
6. Abre esa ejecución y descarga `CamaraPro-apk` (abajo, en "Artifacts").
7. Pasa `app-debug.apk` al teléfono, ábrelo y permite instalar de orígenes desconocidos.

## Alternativa: Android Studio
Abre la carpeta CamaraPro, espera la sincronización, conecta el teléfono y pulsa Run.

Si la compilación falla, copia el mensaje de error y envíalo en el chat.
