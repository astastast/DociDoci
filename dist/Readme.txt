================================================================================
#	General remarks
================================================================================

Follow the instructions in one of the sections below to start DocFetcher. Each
section applies to a different version of the software.

Minimum requirements:
- 64-bit Linux with GTK 3. GTK 2 is not supported.

The main difference between the non-portable and portable version of DocFetcher
lies in where the application's settings and indexes are stored:
- non-portable: somewhere in your home folder
- portable: in the application folder

In case of issues, you can look for more information and help in the following
places:
- Manual: Can be found in the "help" folder inside the DocFetcher folder.
- Website: https://docfetcher.sourceforge.io/
- Forum: https://sourceforge.net/p/docfetcher/discussion/702424/
- Wiki: https://sourceforge.net/p/docfetcher/wiki/Home/


================================================================================
#	DocFetcher, non-portable
================================================================================

After unpacking the downloaded archive, go into the new DocFetcher directory and
double-click on the script DocFetcher.sh to launch the application.

If the script doesn't run or a text editor shows up, make sure the executable
flag has been set on it. If that doesn't work either, you might see a helpful
error message if you start the script from the terminal.

Beware: Do not unpack the files on top of an existing DocFetcher installation.
This will get program files mixed up, potentially causing abnormal program
behavior.


================================================================================
#	DocFetcher, portable
================================================================================

After unpacking the downloaded archive, go into the new DocFetcher directory and
double-click on the script DocFetcher.sh to launch the application.

If the script doesn't run or a text editor shows up, make sure the executable
flag has been set on it. If that doesn't work either, you might see a helpful
error message if you start the script from the terminal.

Beware:

1) The application may not work properly if you extract it into a directory for
which you don't have write permissions.

2) Do not unpack the files on top of an existing DocFetcher installation. This
will get program files mixed up, potentially causing abnormal program behavior.

To transfer your settings and indexes from an older version of portable
DocFetcher to the current version, copy *only* the directories "conf" and
"indexes" from the old application directory into the new one.
