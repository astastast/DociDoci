Bellek sınırı nasıl yükseltilir
=============================
DocFetcher, başlangıçta belirlenen 256&nbsp;MB'lık bir varsayılan bellek sınırına sahiptir. Bu sınır, başlatıcı komut dosyası düzenlenerek yükseltilebilir:

Bir metin düzenleyiciyle `DocFetcher/DocFetcher.sh` başlatıcı komut dosyasını açın ve son satırda, gerektiği gibi `-Xmx256m` ifadesini, örneğin `-Xmx512m` olarak değiştirin.
