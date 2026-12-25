How to raise the memory limit
=============================
DocFetcher has a default memory limit of 256&nbsp;MB, which is set on startup. The limit can be raised by editing the launcher script:

Open the launcher script `DocFetcher/DocFetcher.sh` with a text editor, and in the last line, alter the expression `-Xmx256m` as needed, for example to `-Xmx512m`.
