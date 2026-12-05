# Xena

Lettore musicale per Android che ascolta in streaming una collezione personale conservata in un bucket compatibile con S3 (pensato per Cubbit), senza server intermedi: sfoglia le cartelle del bucket e suona una cartella dall'inizio alla fine, anche a schermo spento.

Licenza: GPL-3.0-or-later (vedi `LICENSE`). Repository privato.

## Cosa fa (versione 0.2)

- **Impostazioni:** endpoint, regione, bucket, cartella iniziale, access key e secret key, a mano oppure importando un file `rclone.conf` (sezioni `type = s3`). Il bucket si sceglie da un menu a tendina con «Elenco» (`ListBuckets`; dopo l'importazione parte da solo) o si scrive a mano, se le chiavi non possono elencare i bucket. Dopo l'importazione propone di eliminare il file, che contiene le chiavi in chiaro. Pulsante «Prova la connessione».
- **Navigazione per cartelle** del bucket: si scende toccando una cartella, si sale con la riga «⬆ Cartella superiore», con il tasto indietro o con le pillole del percorso; l'app riparte dall'ultima cartella aperta; toccando il titolo nel lettore si apre la cartella del brano in corso. Ordinamento naturale (`2 - …` prima di `10 - …`). Mostra solo mp3, flac, m4a, ogg, opus e wav; ignora file nascosti e `._*` di macOS.
- **Suona questa cartella:** tutti i brani in ordine; toccando un brano parte da lì e prosegue.
- **Riproduzione in background** con controlli nella notifica e sulla schermata di blocco; pausa se si staccano le cuffie.

## Come funziona

- **Elenco:** `ListObjectsV2` con `delimiter=/`, seguendo la paginazione oltre i 1000 elementi.
- **Brani:** URL firmati (SigV4, `UNSIGNED-PAYLOAD`) creati al momento dell'apertura di ogni brano da un `ResolvingDataSource` di Media3: la firma (valida un'ora) è sempre fresca, anche in ascolti lunghi e a ogni ricerca nel brano.
- **Firma SigV4:** implementazione propria (`s3/SigV4.kt`), verificata con i vettori ufficiali di AWS nei test.
- **Chiavi:** cifrate con AES-GCM e una chiave dell'Android Keystore (`data/ConfigStore.kt`); non compaiono in log, messaggi o `toString()`. Backup disattivato.
- **Rete:** l'app contatta solo l'endpoint configurato, in HTTPS. Nessuna statistica, pubblicità o servizio di terzi.
- **Componenti:** AndroidX Media3 (ExoPlayer, MediaSession), AndroidX Core e Activity, tutti Apache 2.0.

## Compilazione

GitHub Actions (`.github/workflows/build.yml`) a ogni push su `main`: esegue i test unitari, poi compila l'APK firmato con la chiave fissa del progetto e lo allega all'esecuzione (artifact «Xena»). Con un tag `v*` pubblica anche una release con l'APK.

La chiave di firma è nei segreti del repository (`XENA_KEYSTORE_BASE64`, `XENA_KEYSTORE_PASSWORD`). Una copia è conservata dall'autore fuori dal repository: **se va persa, le nuove versioni non si installeranno sopra quelle vecchie** (bisognerà disinstallare l'app e reinserire le impostazioni).

## Prove da fare sul telefono

- configurazione a mano e da `rclone.conf`;
- cartelle con spazi, accenti e apostrofi nel nome;
- una cartella con più di 1000 elementi;
- un album intero a schermo spento;
- più di un'ora di ascolto continuo (oltre la scadenza delle firme);
- dati mobili senza Wi-Fi;
- messaggio con una chiave sbagliata.
