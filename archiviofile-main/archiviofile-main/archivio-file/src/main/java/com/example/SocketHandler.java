package com.example;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Scanner;

public class SocketHandler {
    public static void main(String[] args) {
        try (Scanner tastiera = new Scanner(System.in)) {
            System.out.println("=== CLIENT ARCHIVIO HTTP ===");
            System.out.println("Comandi disponibili:");
            System.out.println("  GET /risorsa [Accept: tipo/mime] [If-Modified-Since: data]");
            System.out.println("  HEAD /risorsa");
            System.out.println("  PUT /risorsa percorsoFileLocale.txt");
            System.out.println("  ESCI");

            while (true) {
                System.out.print("\n> ");
                String rigaInput = tastiera.nextLine().trim();

                if (rigaInput.isEmpty()) {
                    continue;
                }
                if (rigaInput.equalsIgnoreCase("ESCI")) {
                    break;
                }

                String[] parti = rigaInput.split("\\s+");
                String metodo = parti[0].toUpperCase();

                if (parti.length < 2) {
                    System.out.println("Sintassi non valida. Specifica almeno METODO /risorsa");
                    continue;
                }

                String risorsa = parti[1];

                try (
                    Socket socket = new Socket("localhost", 3000);
                    InputStream rawIn = socket.getInputStream();
                    OutputStream rawOut = socket.getOutputStream()
                ) {
                    if (metodo.equals("PUT")) {
                        // Gestione PUT: richiede un terzo argomento con il file locale da caricare
                        if (parti.length < 3) {
                            System.out.println("Uso: PUT /risorsa percorsoFileLocale (es. PUT /avvisi/test compiti.txt)");
                            continue;
                        }
                        File fileLocale = new File(parti[2]);
                        if (!fileLocale.isFile()) {
                            System.out.println("Errore: il file locale '" + parti[2] + "' non esiste.");
                            continue;
                        }

                        String mime = deduciMime(fileLocale.getName());
                        if (mime == null) {
                            System.out.println("Estensione non supportata per PUT (usa .txt, .md, .csv, .html)");
                            continue;
                        }

                        byte[] datiFile = Files.readAllBytes(fileLocale.toPath());

                        StringBuilder req = new StringBuilder();
                        req.append("PUT ").append(risorsa).append(" HTTP/1.1\r\n");
                        req.append("Host: localhost:3000\r\n");
                        req.append("User-Agent: SocketHandler-Java\r\n");
                        req.append("Content-Type: ").append(mime).append("\r\n");
                        req.append("Content-Length: ").append(datiFile.length).append("\r\n");
                        req.append("\r\n");

                        rawOut.write(req.toString().getBytes(StandardCharsets.UTF_8));
                        rawOut.write(datiFile);
                        rawOut.flush();

                    } else {
                        // Gestione GET o HEAD (con eventuali header opzionali passati da tastiera)
                        StringBuilder req = new StringBuilder();
                        req.append(metodo).append(" ").append(risorsa).append(" HTTP/1.1\r\n");
                        req.append("Host: localhost:3000\r\n");
                        req.append("User-Agent: SocketHandler-Java\r\n");

                        // Se l'utente ha scritto header extra dopo la risorsa (es: GET /avviso Accept: text/markdown)
                        if (parti.length > 2) {
                            String extra = rigaInput.substring(rigaInput.indexOf(risorsa) + risorsa.length()).trim();
                            req.append(extra).append("\r\n");
                        }
                        req.append("\r\n");

                        rawOut.write(req.toString().getBytes(StandardCharsets.UTF_8));
                        rawOut.flush();
                    }

                    // Lettura della risposta dal server (status line + headers fino a \r\n\r\n)
                    String statusLine = leggiRigaCRLF(rawIn);
                    if (statusLine == null) {
                        System.out.println("Connessione chiusa dal server senza risposta.");
                        continue;
                    }

                    System.out.println("\n--- RISPOSTA SERVER ---");
                    System.out.println(statusLine);

                    Map<String, String> respHeaders = new HashMap<>();
                    String headerLine;
                    while ((headerLine = leggiRigaCRLF(rawIn)) != null && !headerLine.isEmpty()) {
                        System.out.println(headerLine);
                        int colon = headerLine.indexOf(':');
                        if (colon > 0) {
                            respHeaders.put(
                                headerLine.substring(0, colon).trim().toLowerCase(),
                                headerLine.substring(colon + 1).trim()
                            );
                        }
                    }
                    System.out.println(); // Riga vuota separatrice

                    // Se non è HEAD e non è 304, legge esattamente Content-Length byte di body
                    boolean haCorpo = !metodo.equals("HEAD") && !statusLine.contains(" 304 ");
                    if (haCorpo && respHeaders.containsKey("content-length")) {
                        int contentLength = Integer.parseInt(respHeaders.get("content-length"));
                        if (contentLength > 0) {
                            byte[] bodyBytes = rawIn.readNBytes(contentLength);
                            System.out.print(new String(bodyBytes, StandardCharsets.UTF_8));
                            if (bodyBytes.length < contentLength) {
                                System.out.println("\n[ATTENZIONE: ricevuti " + bodyBytes.length + " byte su " + contentLength + " dichiarati]");
                            }
                        }
                    }
                    System.out.println("\n-----------------------");

                } catch (IOException e) {
                    System.out.println("Errore di rete con il server: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Legge una riga terminata da \r\n (o \n) direttamente dall'InputStream senza bufferizzare troppo
     * per non rubare byte al corpo binario/UTF-8 successivo.
     */
    private static String leggiRigaCRLF(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int b;
        boolean lettoQualcosa = false;
        while ((b = in.read()) != -1) {
            lettoQualcosa = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buffer.write(b);
            }
        }
        if (!lettoQualcosa && b == -1) {
            return null;
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static String deduciMime(String nomeFile) {
        String lower = nomeFile.toLowerCase();
        if (lower.endsWith(".txt")) return "text/plain; charset=utf-8";
        if (lower.endsWith(".md")) return "text/markdown; charset=utf-8";
        if (lower.endsWith(".csv")) return "text/csv; charset=utf-8";
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        return null;
    }
}