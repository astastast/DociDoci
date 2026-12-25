Taşınabilir Belge Havuzları
==============================

Temel kullanım
-----------
DocFetcher'ın taşınabilir sürümü, esasen tamamen indekslenmiş ve tamamen aranabilir bir belge havuzunu taşımanıza (ve hatta yeniden dağıtmanıza) izin verir. Henüz taşınabilir sürüme sahip değilseniz, [proje web sitesinden] (http://docfetcher.sourceforge.net) indirebilirsiniz.

Taşınabilir sürüm herhangi bir kurulum gerektirmez; arşivin içeriğini seçtiğiniz bir klasöre çıkarmanız yeterlidir. Daha sonra DocFetcher'ı `DocFetcher.sh` başlatıcı komut dosyası aracılığıyla başlatabilirsiniz. Tek gereksinim, makineye bir Java çalışma zamanının, sürüm 1.6 veya daha yeni bir sürümün yüklenmesi gerektiğidir.

<u>Göreceli yollar</u>: Dikkat edilmesi gereken önemli bir nokta, tüm dizinlerin *göreceli yollar* ayarı açık olarak oluşturulması gerektiğidir. Bu olmadan, DocFetcher dosyalarınıza *mutlak* referanslar kaydeder, böylece yalnızca DocFetcher'ı ve dizinlerini taşıyabilirsiniz, ancak dosyalarınızı taşıyamazsınız &mdash; en azından referansları bozmadan. İşte bunu açıklamak için bir örnek:

* Göreceli yol: `../../dosyalarım/bazı-belge.txt`
* Mutlak yol: `/home/user/dosyalarım/bazı-belge.txt`

Göreceli yol temelde DocFetcher'a şu anki konumundan iki seviye yukarı giderek `dosyalarım` klasörüne giderek `bazı-belge.txt` bulabileceğini söyler. Öte yandan, mutlak yol sabit bir referanstır ve DocFetcher'ın mevcut konumundan bağımsızdır, bu nedenle referansı bozmadan `bazı-belge.txt` i taşıyamazsınız (yani DocFetcher dosyayı bulamaz).

Kullanılabilirlik ipuçları
--------------

* ***CD-ROM arşivleme***: Sağduyu, ama yine de: DocFetcher'ı bir CD-ROM'a koyarsanız, tercihlerdeki veya dizinlerdeki değişiklikleri kaydedemezsiniz, bu yüzden CD-ROM'a yazmadan önce her şeyi düzgün bir şekilde yapılandırmayı unutmayın. Ayrıca, bir Java çalışma zamanı yükleyicisi eklemek isteyebilirsiniz.
* ***Farklı program başlıkları***: Taşınabilir belge havuzunuzun yeniden dağıtılması veya birden çok DocFetcher örneğiyle çalışmayı daha az kafa karıştırıcı hale getirmek için, her DocFetcher örneğine farklı bir program penceresi başlığı verebilirsiniz. Bunu yapmak için, tercihler iletişim kutusundaki `Gelişmiş Ayarlar` ı açın ve `UygulamaAdı` ayarını değiştirin.

Uyarılar
--------

* ***`Dizinler` klasörüne dokunmayın***: Dosyalarınızı doğrudan DocFetcher klasörüne koyabilirsiniz, ancak gerekli değildir. Bunu yaparsanız, `dizinler` klasörünü rahat bırakın, çünkü içine koyduğunuz her şey silinebilir!