package com.example;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

public class MioThread extends Thread {

    private final Socket s;

    // Tabella estensioni e tipi MIME (Tappe 3 e 12)
    private static final String[][] TIPI = {
        {"txt",  "text/plain; charset=utf-8"},
        {"md",   "text/markdown; charset=utf-8"},
        {"csv",  "text/csv; charset=utf-8"},
        {"html", "text/html; charset=utf-8"}
    };

    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME;

    public MioThread(Socket s) {
        this.s = s;
    }

    @Override
    public void run() {
        try (
            BufferedReader in = new BufferedReader(
                new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream rawOut = s.getOutputStream()
        ) {
            // 1. Lettura riga di richiesta
            String rigaRichiesta = in.readLine();
            if (rigaRichiesta == null) {
                return; // Connessione chiusa senza inviare nulla
            }

            System.out.println("=== NUOVA RICHIESTA ===");
            System.out.println(rigaRichiesta);

            if (rigaRichiesta.trim().isEmpty()) {
                inviaErrore(rawOut, 400, "Bad Request", "Richiesta vuota.");
                return;
            }

            // 2. Lettura intestazioni fino alla riga vuota (Tappa 7)
            Map<String, String> headers = new HashMap<>();
            String rigaHeader;
            boolean rigaVuotaTrovata = false;

            while ((rigaHeader = in.readLine()) != null) {
                System.out.println(rigaHeader);
                if (rigaHeader.isEmpty()) {
                    rigaVuotaTrovata = true;
                    break;
                }
                int idxDuePunti = rigaHeader.indexOf(':');
                if (idxDuePunti <= 0) {
                    inviaErrore(rawOut, 400, "Bad Request", "Intestazione malformata (manca ':').");
                    return;
                }
                String nomeHeader = rigaHeader.substring(0, idxDuePunti).trim().toLowerCase();
                String valoreHeader = rigaHeader.substring(idxDuePunti + 1).trim();
                headers.put(nomeHeader, valoreHeader);
            }

            if (!rigaVuotaTrovata) {
                return; // Connessione interrotta prima della riga vuota
            }

            if (headers.containsKey("user-agent")) {
                System.out.println("[Client]: " + headers.get("user-agent"));
            }

            // 3. Parsing della riga di richiesta (Tappe 6 e 8: METODO /risorsa HTTP/1.x)
            String[] parti = rigaRichiesta.trim().split("\\s+");
            if (parti.length != 3) {
                inviaErrore(rawOut, 400, "Bad Request", "La riga di richiesta deve avere 3 parti.");
                return;
            }

            String metodo = parti[0];
            String risorsa = parti[1];
            String versione = parti[2];

            // Controllo versione protocollo (Tappa 8: HTTP/1.0 e HTTP/1.1)
            if (!versione.startsWith("HTTP/")) {
                inviaErrore(rawOut, 400, "Bad Request", "Protocollo non riconosciuto.");
                return;
            }
            if (!versione.equals("HTTP/1.0") && !versione.equals("HTTP/1.1")) {
                inviaErrore(rawOut, 505, "HTTP Version Not Supported", "Versione HTTP non supportata.");
                return;
            }

            // Controllo comando/metodo (Tappe 8 e 10: GET, HEAD, PUT)
            if (!metodo.equals("GET") && !metodo.equals("HEAD") && !metodo.equals("PUT")) {
                inviaErrore(rawOut, 501, "Not Implemented", "Metodo " + metodo + " non supportato.");
                return;
            }

            // Validazione percorso e protezione Path Traversal (Tappa 9)
            if (!risorsaValida(risorsa)) {
                inviaErrore(rawOut, 400, "Bad Request", "Percorso risorsa non valido.");
                return;
            }

            // Smistamento in base al metodo HTTP
            switch (metodo) {
                case "GET":
                    gestisciLettura(rawOut, risorsa, headers, false);
                    break;
                case "HEAD":
                    gestisciLettura(rawOut, risorsa, headers, true);
                    break;
                case "PUT":
                    gestisciScrittura(in, rawOut, risorsa, headers);
                    break;
            }

        } catch (IOException e) {
            System.out.println("Errore di comunicazione con il client: " + e.getMessage());
        } finally {
            try {
                s.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    /**
     * Gestisce GET (soloHeaders = false) e HEAD (soloHeaders = true),
     * inclusa la navigazione delle cartelle (Tappa 12) e Last-Modified (Tappa 11).
     */
    private void gestisciLettura(OutputStream rawOut, String risorsa, Map<String, String> headers, boolean soloHeaders) throws IOException {
        File root = new File("documenti");
        String percorsoRelativo = risorsa.substring(1); // Rimuove '/' iniziale
        File target = percorsoRelativo.isEmpty() ? root : new File(root, percorsoRelativo);

        // Tappa 12: Se la risorsa è una cartella, genera la pagina indice HTML
        if (target.isDirectory()) {
            // Facoltativo Tappa 12: se esiste index.html nella cartella, serve quello
            File indexFile = new File(target, "index.html");
            if (indexFile.isFile()) {
                inviaFileConCache(rawOut, indexFile, "text/html; charset=utf-8", headers, soloHeaders);
            } else {
                String htmlIndice = generaIndiceHtml(target, risorsa);
                byte[] bodyBytes = htmlIndice.getBytes(StandardCharsets.UTF_8);
                inviaRisposta(rawOut, 200, "OK", "text/html; charset=utf-8", null, soloHeaders ? null : bodyBytes, bodyBytes.length);
            }
            return;
        }

        // Ricerca del file con negoziazione Accept (Tappe 2, 3, 7)
        String acceptHeader = headers.get("accept");
        List<String> tipiRichiesti = parseAccept(acceptHeader);

        File fileTrovato = null;
        String mimeTrovato = null;
        boolean esisteConAltroTipo = false;

        if (tipiRichiesti == null) {
            // Nessun Accept o presenza di */* -> usa ordine della tabella TIPI
            for (String[] rigaTipo : TIPI) {
                File candidato = new File(root, percorsoRelativo + "." + rigaTipo[0]);
                if (candidato.isFile()) {
                    fileTrovato = candidato;
                    mimeTrovato = rigaTipo[1];
                    break;
                }
            }
        } else {
            // Prova solo i tipi richiesti nell'ordine specificato dal client
            for (String mimeAccettato : tipiRichiesti) {
                String ext = estensioneDaMime(mimeAccettato);
                if (ext != null) {
                    File candidato = new File(root, percorsoRelativo + "." + ext);
                    if (candidato.isFile()) {
                        fileTrovato = candidato;
                        mimeTrovato = mimeCompletoDaEstensione(ext);
                        break;
                    }
                }
            }
            // Se non trovato nei tipi richiesti, verifica se esiste con un'altra estensione (per 406)
            if (fileTrovato == null) {
                for (String[] rigaTipo : TIPI) {
                    File candidato = new File(root, percorsoRelativo + "." + rigaTipo[0]);
                    if (candidato.isFile()) {
                        esisteConAltroTipo = true;
                        break;
                    }
                }
            }
        }

        if (fileTrovato == null) {
            if (esisteConAltroTipo) {
                inviaErrore(rawOut, 406, "Not Acceptable", "Il file esiste ma non nel formato richiesto.");
            } else {
                inviaErrore(rawOut, 404, "Not Found", "La risorsa \"" + risorsa + "\" non esiste.");
            }
            return;
        }

        inviaFileConCache(rawOut, fileTrovato, mimeTrovato, headers, soloHeaders);
    }

    /**
     * Invia un file gestendo Last-Modified e If-Modified-Since -> 304 Not Modified (Tappa 11).
     */
    private void inviaFileConCache(OutputStream rawOut, File file, String mimeType, Map<String, String> headers, boolean soloHeaders) throws IOException {
        long lastModMillis = file.lastModified();
        String lastModifiedStr = RFC_1123.format(Instant.ofEpochMilli(lastModMillis).atZone(ZoneOffset.UTC));

        // Controllo If-Modified-Since (Tappa 11)
        if (headers.containsKey("if-modified-since")) {
            try {
                Instant dataClient = ZonedDateTime.parse(headers.get("if-modified-since"), RFC_1123).toInstant();
                if (lastModMillis / 1000 <= dataClient.getEpochSecond()) {
                    // 304 Not Modified (senza contenuto)
                    Map<String, String> extraHeaders = new LinkedHashMap<>();
                    extraHeaders.put("Last-Modified", lastModifiedStr);
                    inviaRisposta(rawOut, 304, "Not Modified", null, extraHeaders, null, 0);
                    return;
                }
            } catch (DateTimeParseException ignored) {
                // Se la data non è nel formato corretto, ignora l'intestazione come da traccia
            }
        }

        try {
            byte[] dati = Files.readAllBytes(file.toPath());
            Map<String, String> extraHeaders = new LinkedHashMap<>();
            extraHeaders.put("Last-Modified", lastModifiedStr);
            inviaRisposta(rawOut, 200, "OK", mimeType, extraHeaders, soloHeaders ? null : dati, dati.length);
        } catch (IOException e) {
            inviaErrore(rawOut, 500, "Internal Server Error", "Impossibile leggere il file dal disco.");
        }
    }

    /**
     * Gestisce PUT per creare o sovrascrivere un file (Tappa 10).
     */
    private void gestisciScrittura(BufferedReader in, OutputStream rawOut, String risorsa, Map<String, String> headers) throws IOException {
        if (risorsa.equals("/")) {
            inviaErrore(rawOut, 400, "Bad Request", "Impossibile scrivere sulla radice.");
            return;
        }

        // Controllo Content-Length (411 se mancante, 400 se invalido)
        String contentLengthStr = headers.get("content-length");
        if (contentLengthStr == null) {
            inviaErrore(rawOut, 411, "Length Required", "Intestazione Content-Length obbligatoria.");
            return;
        }

        int lunghezza;
        try {
            lunghezza = Integer.parseInt(contentLengthStr);
            if (lunghezza < 0) {
                inviaErrore(rawOut, 400, "Bad Request", "Content-Length negativo.");
                return;
            }
        } catch (NumberFormatException e) {
            inviaErrore(rawOut, 400, "Bad Request", "Content-Length non numerico.");
            return;
        }

        // Controllo Content-Type (400 se mancante, 415 se non supportato)
        String contentType = headers.get("content-type");
        if (contentType == null || contentType.isEmpty()) {
            inviaErrore(rawOut, 400, "Bad Request", "Intestazione Content-Type obbligatoria.");
            return;
        }

        String mimeBase = contentType.split(";")[0].trim().toLowerCase();
        String estensione = estensioneDaMime(mimeBase);
        if (estensione == null) {
            inviaErrore(rawOut, 415, "Unsupported Media Type", "Tipo MIME non supportato: " + mimeBase);
            return;
        }

        // Verifica esistenza cartella di destinazione (404 se la sottocartella non esiste)
        File root = new File("documenti");
        String percorsoRelativo = risorsa.substring(1) + "." + estensione;
        File fileDestinazione = new File(root, percorsoRelativo);
        File cartellaPadre = fileDestinazione.getParentFile();

        if (cartellaPadre == null || !cartellaPadre.isDirectory()) {
            inviaErrore(rawOut, 404, "Not Found", "La cartella di destinazione non esiste.");
            return;
        }

        // Lettura esatta di 'lunghezza' byte dal body della richiesta (Tappa 10)
        StringBuilder corpo = new StringBuilder();
        int byteLetti = 0;
        while (byteLetti < lunghezza) {
            int c = in.read();
            if (c == -1) {
                break; // Contenuto troncato rispetto a Content-Length
            }
            corpo.append((char) c);
            byteLetti += String.valueOf((char) c).getBytes(StandardCharsets.UTF_8).length;
        }

        if (byteLetti < lunghezza) {
            inviaErrore(rawOut, 400, "Bad Request", "Contenuto ricevuto più corto di Content-Length.");
            return;
        }

        boolean esistevaGia = fileDestinazione.exists();
        try {
            Files.write(fileDestinazione.toPath(), corpo.toString().getBytes(StandardCharsets.UTF_8));
            if (esistevaGia) {
                inviaRisposta(rawOut, 200, "OK", "text/plain; charset=utf-8", null,
                        "File aggiornato con successo.\n".getBytes(StandardCharsets.UTF_8),
                        "File aggiornato con successo.\n".getBytes(StandardCharsets.UTF_8).length);
            } else {
                inviaRisposta(rawOut, 201, "Created", "text/plain; charset=utf-8", null,
                        "File creato con successo.\n".getBytes(StandardCharsets.UTF_8),
                        "File creato con successo.\n".getBytes(StandardCharsets.UTF_8).length);
            }
        } catch (IOException e) {
            inviaErrore(rawOut, 500, "Internal Server Error", "Errore durante il salvataggio del file.");
        }
    }

    /**
     * Genera la pagina HTML dell'indice per una directory (Tappa 12).
     */
    private String generaIndiceHtml(File cartella, String risorsa) {
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html>\n<html>\n<head><meta charset=\"utf-8\"><title>Archivio ")
            .append(risorsa)
            .append("</title></head>\n<body>\n  <h1>Archivio ")
            .append(risorsa)
            .append("</h1>\n  <ul>\n");

        File[] elementi = cartella.listFiles();
        if (elementi != null) {
            Arrays.sort(elementi, Comparator.comparing(File::getName));

            // 1. Prima le sottocartelle
            for (File f : elementi) {
                if (f.isDirectory()) {
                    String link = risorsa.equals("/") ? "/" + f.getName() : risorsa + "/" + f.getName();
                    html.append("    <li><a href=\"").append(link).append("\">")
                        .append(f.getName()).append("/</a></li>\n");
                }
            }

            // 2. Poi i file con estensione ammessa
            for (File f : elementi) {
                if (f.isFile()) {
                    String nome = f.getName();
                    int punto = nome.lastIndexOf('.');
                    if (punto > 0) {
                        String nomeSenzaExt = nome.substring(0, punto);
                        String ext = nome.substring(punto + 1);
                        if (mimeCompletoDaEstensione(ext) != null) {
                            String link = risorsa.equals("/") ? "/" + nomeSenzaExt : risorsa + "/" + nomeSenzaExt;
                            html.append("    <li><a href=\"").append(link).append("\">")
                                .append(nomeSenzaExt).append("</a> (")
                                .append(ext).append(", ").append(f.length()).append(" byte)</li>\n");
                        }
                    }
                }
            }
        }

        html.append("  </ul>\n");
        if (!risorsa.equals("/")) {
            html.append("  <p><a href=\"/\">Torna all'inizio</a></p>\n");
        }
        html.append("</body>\n</html>\n");
        return html.toString();
    }

    /**
     * Validazione percorso risorsa (Tappa 9):
     * - Deve iniziare con '/'
     * - La radice "/" è valida
     * - Ogni segmento non deve essere vuoto e non deve contenere '.' o '\' o spazi
     */
    private boolean risorsaValida(String risorsa) {
        if (risorsa == null || !risorsa.startsWith("/") || risorsa.contains("\\") || risorsa.contains(" ")) {
            return false;
        }
        if (risorsa.equals("/")) {
            return true;
        }
        if (risorsa.endsWith("/")) {
            return false; // Es. "/avvisi/" rifiutato come da traccia
        }
        String[] segmenti = risorsa.split("/");
        // segmenti[0] è vuoto perché inizia con '/'
        for (int i = 1; i < segmenti.length; i++) {
            String seg = segmenti[i];
            if (seg.isEmpty() || seg.contains(".")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Parsifica l'intestazione Accept restituendo la lista dei tipi MIME richiesti,
     * oppure null se Accept è assente o contiene "* /*".
     */
    private List<String> parseAccept(String acceptHeader) {
        if (acceptHeader == null || acceptHeader.trim().isEmpty()) {
            return null;
        }
        List<String> risultato = new ArrayList<>();
        String[] parti = acceptHeader.split(",");
        for (String p : parti) {
            String tipoBase = p.split(";")[0].trim().toLowerCase();
            if (tipoBase.equals("*/*")) {
                return null;
            }
            if (!tipoBase.isEmpty()) {
                risultato.add(tipoBase);
            }
        }
        return risultato.isEmpty() ? null : risultato;
    }

    private String estensioneDaMime(String mimeBase) {
        for (String[] riga : TIPI) {
            String mimeTabella = riga[1].split(";")[0].trim().toLowerCase();
            if (mimeTabella.equals(mimeBase.toLowerCase())) {
                return riga[0];
            }
        }
        return null;
    }

    private String mimeCompletoDaEstensione(String ext) {
        for (String[] riga : TIPI) {
            if (riga[0].equalsIgnoreCase(ext)) {
                return riga[1];
            }
        }
        return null;
    }

    /**
     * Invia una risposta HTTP/1.0 formattata con \r\n per status line e header.
     */
    private void inviaRisposta(OutputStream rawOut, int codice, String frase, String contentType,
                               Map<String, String> extraHeaders, byte[] body, int contentLength) throws IOException {
        System.out.println("-> Risposta: HTTP/1.0 " + codice + " " + frase);

        StringBuilder headerBuilder = new StringBuilder();
        headerBuilder.append("HTTP/1.0 ").append(codice).append(" ").append(frase).append("\r\n");

        if (contentType != null) {
            headerBuilder.append("Content-Type: ").append(contentType).append("\r\n");
        }
        if (codice != 304) {
            headerBuilder.append("Content-Length: ").append(contentLength).append("\r\n");
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                headerBuilder.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
            }
        }
        headerBuilder.append("Connection: close\r\n");
        headerBuilder.append("\r\n");

        rawOut.write(headerBuilder.toString().getBytes(StandardCharsets.UTF_8));
        if (body != null && body.length > 0) {
            rawOut.write(body);
        }
        rawOut.flush();
    }

    private void inviaErrore(OutputStream rawOut, int codice, String frase, String messaggio) throws IOException {
        byte[] body = (messaggio + "\n").getBytes(StandardCharsets.UTF_8);
        inviaRisposta(rawOut, codice, frase, "text/plain; charset=utf-8", null, body, body.length);
    }
}