Come aumentare la quantità di memoria disponibile
=============================
DocFetcher ha un limite prefissato di memoria disponibile di 256&nbsp;MB. Esso viene impostato all'avvio del programma. Può venire aumentato modificando lo script di avvio.

In questo caso bisogna aprire con un editor di testo lo script di avvio del programma (cioè `DocFetcher/DocFetcher.sh`) e modificare, secondo necessità, l'espressione `-Xmx256m` presente nell'ultima riga. Per esempio: `-Xmx512m`
