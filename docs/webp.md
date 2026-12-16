# Utilizzo delle immagini WebP

Queste istruzioni si riferiscono a Snello **6.0.0-RC3** o successivo.

## Richiedere un WebP

Usa l'UUID del documento nell'URL:

```text
GET https://TUO-SITO/api/documents/UUID/webp
```

Puoi usare l'URL direttamente in una pagina:

```html
<img src="https://TUO-SITO/api/documents/UUID/webp" alt="">
```

## Percorso pubblico `/media/{uuid}` del sito beta

Sul sito beta è disponibile anche un URL nel formato:

```text
https://beta.pietraiadeipoeti.it/media/UUID
```

La risorsa verificata (`/media/781d59c6-7076-4cce-8c1f-d27d75881961`) risponde con `Content-Type: image/webp`. Questo conferma che quell'URL serve un'immagine WebP, ma non che la converta durante la richiesta.

Il percorso `/media/{uuid}` non è esposto da `DocumentServiceRs` né descritto come endpoint REST di Snello in questo repository: il suo comportamento dipende dalla configurazione del sito beta e non è garantito per altre installazioni. Per richiedere la generazione on-demand documentata da Snello, usa `/api/documents/{uuid}/webp`.

### Cosa succede

1. Alla prima richiesta, Snello restituisce subito l'immagine originale e avvia la conversione in background.
2. Quando la conversione termina, le richieste successive restituiscono il WebP con `Content-Type: image/webp`.
3. Il WebP viene conservato per le richieste successive. L'immagine originale non viene modificata.

La conversione è asincrona: non è garantito che il WebP sia già pronto alla seconda richiesta. Se necessario, riprova dopo qualche secondo.

La conversione riguarda immagini originali JPEG e PNG. Per gli altri formati la rotta restituisce l'originale senza avviare la conversione.

> Browser e CDN potrebbero memorizzare la prima risposta, che contiene l'originale. Configura la cache tenendo conto di questo comportamento.

## Richiedere un WebP ridimensionato

```text
GET https://TUO-SITO/api/documents/UUID/webp?format=400x400
```

Il risultato è un WebP contenuto entro 400 x 400 pixel, mantenendo le proporzioni. Alla prima richiesta viene restituito l'originale, **non ridimensionato**, mentre il derivato viene generato in background.

## Verificare la risposta

Sostituisci `TUO-SITO` e `UUID` con i valori effettivi:

```bash
curl -sS -D intestazioni.txt -o risposta.bin \
  "https://TUO-SITO/api/documents/UUID/webp"

cat intestazioni.txt
file risposta.bin
```

Ripeti la richiesta dopo qualche secondo. A conversione completata:

- nelle intestazioni trovi `Content-Type: image/webp`;
- `file risposta.bin` riconosce il contenuto come WebP.

Se l'API richiede autenticazione nel tuo ambiente, aggiungi le credenziali previste dalla tua configurazione.

## Derivati precedenti alla RC3

Se un documento era già stato marcato con il formato `webp` prima della RC3, ma il derivato corrispondente manca, occorre correggere quel metadato. La release non riallinea automaticamente i vecchi derivati.

## All-in-one

Le immagini all-in-one della RC3 sono state pubblicate. Per usare la nuova funzionalità, aggiorna il server alla nuova immagine.
