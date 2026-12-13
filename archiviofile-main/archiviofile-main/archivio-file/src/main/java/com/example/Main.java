package com.example;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

public class Main {
    public static void main(String[] args) throws IOException {
        File cartellaDoc = new File("documenti");
        if (!cartellaDoc.exists()) {
            cartellaDoc.mkdirs();
        }

        try (ServerSocket ss = new ServerSocket(3000)) {
            System.out.println("Server Archivio HTTP avviato sulla porta 3000...");
            System.out.println("Cartella documenti: " + cartellaDoc.getAbsolutePath());
            while (true) {
                Socket s = ss.accept();
                MioThread t = new MioThread(s);
                t.start();
            }
        }
    }
}