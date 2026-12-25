#!/usr/bin/env python3

#===============================================================================
# Build: Compilation
#===============================================================================

import os, os.path as osp, re, shutil, subprocess, sys
from datetime import datetime
from os.path import join
from build_lib import *

# Change current directory to script directory
os.chdir(osp.dirname(osp.abspath(sys.argv[0])))

# Set up constants
app_name = "DocFetcher"
version = to_lines("current-version.txt", True, True, "#")[0]
major_version = version.split(".")[0] + ".0"
package = "net.sourceforge.docfetcher"
package_sub_path = join(*package.split("."))
main_class = "Main"
start_time = datetime.now()
build_dir = "build"
build_time = start_time.strftime("%Y%m%d-%H%M%S")

skip_classes = [
	"net.sourceforge.docfetcher.man",
]
skip_jar_regexes = [
	r".*-sources\.jar"  # Source JARs
]

skip_recompilation = False
compile_only = False

if "skip" in sys.argv[1:]:
	skip_recompilation = True
elif "compile" in sys.argv[1:]:
	compile_only = True
else:
	print(
		"Hint: To skip recompilation, " +
		"run this script with a 'skip' argument."
	)
	print(
		"Hint: To only compile the main jar, " +
		"run this script with a 'compile' argument."
	)
	print(
		"Hint: To build only the headless server distribution, " +
		"run this script with a 'server' argument."
	)

# Fail if build directory is a file
if osp.isfile(build_dir):
	fail("Can't create build directory, a file with that name already exists.")

# The headless server distribution bundles no JRE, so it doesn't need the
# build-jre.txt configuration that the full builds require. It does
# need the JDK compiler and archiver on PATH - check early with a clear message.
if "server" in sys.argv[1:]:
	jre_dir = None
	missing_tools = [t for t in ("javac", "jar") if shutil.which(t) is None]
	if missing_tools:
		msg = [
			"Required JDK tool(s) not found on PATH: " + ", ".join(missing_tools) + ".",
			"A full JDK (not just a JRE) 17 or newer is required to build.",
		]
		msg.append("On Debian/Ubuntu:  sudo apt install openjdk-21-jdk-headless")
		msg.append("(then re-run this script)")
		fail("\n".join(msg))
else:
	jre_dir = get_jre_dir("build-jre.txt")

print("Cleaning build directory...")
do_skip_recompilation = clean_dir(
	build_dir,
	["classes"] if skip_recompilation else []
)

jar_files = collect_jar_files("lib")

print("Checking jar file Eclipse signatures...")
signature_filenames = ['META-INF/ECLIPSE_.RSA', 'META-INF/ECLIPSE_.SF']
failed_jar_files = []
for jar_file in jar_files:
	if not check_jar_eclipse_signatures(jar_file, signature_filenames):
		failed_jar_files.append(jar_file)
if failed_jar_files:
	msg = [
		"Please remove these Eclipse signature files " +
		"from the jar files below:"
	]
	for filename in signature_filenames:
		msg.append(f"- {filename}")
	msg.append("Jar files:")
	for jar_file in failed_jar_files:
		msg.append(f"- {jar_file}")
	fail("\n".join(msg))

if do_skip_recompilation:
	print("Skipping compilation...".upper())
else:
	compile(
		build_dir, package_sub_path, main_class, jar_files,
		skip_classes
	)

print("Creating jar archives...")
program_conf_dest = join(
	build_dir, "classes", package_sub_path,
	"program-conf.txt"
)
os.makedirs(osp.dirname(program_conf_dest), exist_ok=True)
shutil.copyfile("dist/program-conf.txt", program_conf_dest)
settings_conf_dest = join(
	build_dir, "classes", package_sub_path,
	"enums", "settings-conf-header.txt"
)
os.makedirs(osp.dirname(settings_conf_dest), exist_ok=True)
shutil.copyfile(
	"src/net/sourceforge/docfetcher/enums/settings-conf-header.txt",
	settings_conf_dest
)
shutil.copyfile(
	"src/log4j2.xml",
	join(build_dir, "classes", "log4j2.xml")
)
tika_mime_path = join(build_dir, "classes", "org", "apache", "tika", "mime")
os.makedirs(tika_mime_path, exist_ok=True)
shutil.copyfile(
	"src/org/apache/tika/mime/tika-mimetypes.xml",
	join(tika_mime_path, "tika-mimetypes.xml")
)
def create_jar(is_portable: bool) -> str:
	classes_dir = join(build_dir, "classes")
	sys_conf_str = strip_lines("""
		ProgramName=%s
		IsPortable=%s
		ProgramVersion=%s
		BuildDate=%s
	""") % (app_name, str(is_portable).lower(), version, build_time)
	to_file(
		join(classes_dir, package_sub_path, "system-conf.txt"), sys_conf_str
	)
	edition = "portable" if is_portable else "nonportable"
	main_jar_file = join(
		build_dir,
		"%s-%s-%s_%s.jar" % (package, version, edition, build_time)
	)
	# Create JAR with all compiled classes
	package_root = package.split(".")[0]  # "net" from "net.sourceforge.docfetcher"
	call(
		"jar", "cfe",
		main_jar_file,
		package + "." + main_class,
		"-C", classes_dir, package_root
	)
	# Add remaining directories (org, etc.) to the JAR
	for name in os.listdir(classes_dir):
		if name == package_root:
			continue
		call("jar", "uf", main_jar_file, "-C", classes_dir, name)
	return main_jar_file
main_jar_file_portable = create_jar(True)
main_jar_file_nonportable = create_jar(False)

if compile_only:
	exit(0)


# string -> None
def create_server_distribution(main_jar_file):
	"""Assembles a headless server distribution under build/docfetcher-server/.

	Layout: docfetcher.jar + lib/*.jar + lang/ + web/ + program-conf.txt +
	launch scripts + install scripts (dist/server/*). Entry point:
	net.sourceforge.docfetcher.server.Main.
	"""
	dst = join(build_dir, "docfetcher-server")
	if osp.isdir(dst):
		shutil.rmtree(dst)
	os.makedirs(join(dst, "lib"))

	shutil.copyfile(main_jar_file, join(dst, "docfetcher.jar"))

	# This includes the SWT jar; the server simply never creates an SWT Display.
	for jar_file in jar_files:
		name = osp.basename(jar_file)
		if any((re.fullmatch(r, name) for r in skip_jar_regexes)):
			continue
		shutil.copyfile(jar_file, join(dst, "lib", name))

	# Native libraries (jnotify), so the server can watch the index directory for
	# changes made by a co-located desktop instance.
	for native_file in collect_files_by_extension("lib", ["so"]):
		shutil.copyfile(native_file, join(dst, "lib", osp.basename(native_file)))

	shutil.copytree("dist/lang", join(dst, "lang"))
	shutil.copytree("dist/web", join(dst, "web"))
	shutil.copyfile("dist/program-conf.txt", join(dst, "program-conf.txt"))
	os.makedirs(join(dst, "misc"))
	shutil.copyfile("dist/paths.txt", join(dst, "misc/paths.txt"))

	# Server-only override file. Loaded on top of program-conf.txt (and the
	# desktop app's shared config), so an operator can change just the server
	# settings without disturbing anything else.
	to_file(join(dst, "server-conf.txt"), strip_lines("""
		# Server-only settings. Values set here OVERRIDE program-conf.txt and the
		# desktop application's shared configuration, for this server only.
		# Remove the leading '#' to activate a setting.
		#
		#WebServerHost = 0.0.0.0
		#WebServerPort = 28835
		#WebServerThreads = 8
		#WebAllowIndexEditing = true
		#WebAllowFileDownload = true
	"""))

	# Launch scripts, the systemd unit and the install/uninstall scripts.
	# Force LF line endings on the ones that must run on Linux.
	for name in sorted(os.listdir("dist/server")):
		src = join("dist/server", name)
		if not osp.isfile(src):
			continue
		out = join(dst, name)
		if name.endswith((".sh", ".service")):
			copyfile_convert_line_endings(src, out, "\n")
			if name.endswith(".sh"):
				make_executable(out)
		else:
			shutil.copyfile(src, out)

	to_file(join(dst, "Readme.txt"), strip_lines("""
		DocFetcher server edition
		=========================
		Quick start: run ./docfetcher-server.sh, then open
		http://localhost:28835/ in a browser.

		Install as a background service on Ubuntu/Debian:
		  sudo ./install-ubuntu.sh [--host 0.0.0.0] [--port N]
		Remove it again with ./uninstall-ubuntu.sh.
		Full Ubuntu service guide: INSTALL-ubuntu.md

		The server searches and manages the Lucene indexes found in the
		DocFetcher data directory. Set the DOCFETCHER_HOME environment variable,
		or the 'indexes' entry in misc/paths.txt, to point it elsewhere.
		Configuration lives in program-conf.txt (WebServerHost, WebServerPort,
		WebServerThreads, WebAllowIndexEditing, WebAllowFileDownload).
		JVM options: set the DOCFETCHER_JAVA_OPTS environment variable.
	"""))

	print("Server distribution created at: " + dst)


if "server" in sys.argv[1:]:
	create_server_distribution(main_jar_file_nonportable)
	exit(0)

licenses_file = deploy_licenses(build_dir)

print("Building documentation...")
subprocess.run(["uv", "run", "python", "build.py"], cwd="doc", check=True)

#===============================================================================
# Build utilities
#===============================================================================

# string, boolean, boolean -> None
def create_base_build(dst, is_portable):
	if is_portable:
		os.makedirs(join(dst, "conf"), exist_ok=True)
		shutil.copyfile(
			"dist/program-conf.txt",
			join(dst, "conf/program-conf.txt")
		)
	
	# Copy built documentation from doc/output to dst/help
	help_dir = "doc/output"
	if osp.isdir(help_dir):
		doc_dst = join(dst, "help")
		os.makedirs(doc_dst, exist_ok=True)
		help_langs = [d for d in os.listdir(help_dir) if osp.isdir(join(help_dir, d))]
		if help_langs:
			print(f"Copying documentation...")
			for lang_name in help_langs:
				lang_src = join(help_dir, lang_name)
				dst_lang = join(doc_dst, lang_name)
				if osp.exists(dst_lang):
					shutil.rmtree(dst_lang)
				shutil.copytree(lang_src, dst_lang)
		else:
			print("Warning: No documentation languages found in dist/help")
	else:
		print("Warning: dist/help directory not found - no documentation will be included")

	# Copy language resource files from dist/lang to dst/lang
	lang_src_dir = "dist/lang"
	if osp.isdir(lang_src_dir):
		print("Copying language resource files...")
		lang_dst_dir = join(dst, "lang")
		if osp.exists(lang_dst_dir):
			shutil.rmtree(lang_dst_dir)
		shutil.copytree(lang_src_dir, lang_dst_dir)
	else:
		print("Warning: dist/lang directory not found - no language resources will be included")

	copy_img_files("dist/img", join(dst, "img"))
	
	os.makedirs(join(dst, "lib"), exist_ok=True)
	info_str = strip_lines("""
		major_version=%s
		is_portable=%s
	""") % (major_version, str(is_portable).lower())
	to_file(join(dst, "lib", "daemon-info.txt"), info_str)
	
	os.makedirs(join(dst, "misc"), exist_ok=True)
	shutil.copyfile(licenses_file, join(dst, "misc/licenses.zip"))
	shutil.copyfile("dist/paths.txt", join(dst, "misc/paths.txt"))
	
	shutil.copyfile(
		"dist/Readme.txt",
		join(dst, "Readme.txt")
	)

	shutil.copytree(join("dist", "py4j"), join(dst, "py4j"))
	shutil.copyfile(join("dist", "search.py"), join(dst, "search.py"))
	make_executable(join(dst, "search.py"))
	
	# Create an empty file 'indexes/.indexes.txt' to let the daemon know we're
	# the portable version.
	if is_portable:
		os.makedirs(join(dst, "indexes"), exist_ok=True)
		to_file(join(dst, "indexes/.indexes.txt"), "")
	
	if is_portable:
		main_jar_file = main_jar_file_portable
	else:
		main_jar_file = main_jar_file_nonportable
	
	native_lib_files = collect_files_by_extension("lib", ["so"])
	for lib_file in [main_jar_file] + jar_files + native_lib_files:
		name = osp.basename(lib_file)
		if any((re.fullmatch(r, name) for r in skip_jar_regexes)):
			continue
		shutil.copyfile(lib_file, join(dst, "lib", name))

#===============================================================================
# Build: Portable + Non-Portable
#===============================================================================

for is_portable in [True, False]:
	portable_str = "Portable" if is_portable else "Non-Portable"
	print("Creating %s build..." % portable_str)
	app_dirname = "%s-%s-Linux-64bit-%s" % (
		app_name, version, portable_str.replace("-", "")
	)
	app_dir = join(build_dir, app_dirname)
	create_base_build(app_dir, is_portable)

	# Copy DocFetcher launcher
	copy_shell_script(
		"dist/launchers/launcher-linux.sh", join(app_dir, "%s.sh" % app_name),
		subst = {"main_class": package + "." + main_class},
		subst_ignore = ["classpath", "f"]
	)

	# Copy DocFetcher daemon
	dst_daemon = join(app_dir, "docfetcher-daemon-linux")
	shutil.copyfile("dist/daemon/docfetcher-daemon-linux", dst_daemon)
	make_executable(dst_daemon)

	add_jre(jre_dir, join(app_dir, "jre"))
	zip_path = join(build_dir, app_dirname + ".zip")
	zip_dir(app_dir, zip_path, True)

dur = datetime.now() - start_time
print("Total elapsed time: " + to_human_readable_duration(dur))
