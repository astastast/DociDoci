#!/usr/bin/env python3

#===============================================================================
# General utility functions
#===============================================================================

# *args -> [string]
def flatten_args(*args):
	args2 = []
	for arg in args:
		if isinstance(arg, (list, tuple)):
			args2 += flatten_args(*arg)
		else:
			args2.append(str(arg))
	return args2

# ([string] | *string) -> int
def call(*args):
	import subprocess as sub
	p = sub.Popen(flatten_args(*args))
	p.communicate()
	return p.wait()

# ([string] | *string) -> int
def call_silent(*args):
	import os, subprocess as sub
	DEVNULL = open(os.devnull, "wb")
	p = sub.Popen(flatten_args(*args), stdout=DEVNULL, stderr=DEVNULL)
	p.communicate()
	return p.wait()

# [string] -> string
def get_output(*args):
	import subprocess as sub
	process = sub.Popen(flatten_args(*args), stdout=sub.PIPE, stderr=sub.PIPE)
	output, errors = process.communicate()
	return output.decode("utf-8").strip()

# None -> int
def get_term_width():
	import os
	return os.get_terminal_size().columns

# string, string -> string
def strip_lines(string, line_sep="\n"):
	s = string.strip()
	lines = []
	for line in s.splitlines():
		lines.append(line.strip())
	return line_sep.join(lines)

# string, boolean, boolean, string, string -> [string]
def to_lines(file_path, strip=False, omit_empty=False, comment_char="", encoding="utf-8"):
	with open(file_path, "r", encoding=encoding) as f:
		if not strip and not omit_empty:
			lines = [x.rstrip("\r\n") for x in f.readlines()]
			if comment_char != "":
				lines = [x for x in lines if not x.lstrip().startswith(comment_char)]
			return lines
		lines = []
		for line in f.readlines():
			if strip:
				line = line.strip()
				if comment_char != "" and line.startswith(comment_char):
					continue
			else:
				line = line.rstrip("\r\n")
				if comment_char != "" and line.lstrip().startswith(comment_char):
					continue
			if omit_empty and line == "":
				continue
			lines.append(line)
		return lines

def to_props(file_path: str) -> dict[str, str]:
	"""Assuming the given file is a properties file, loads the "key=value" lines
	in it and returns them as a dictionary. Commenting out lines using the '#'
	character is supported. Blank lines and lines not containing a '=' character
	are ignored. In case of duplicate keys, keys found later are ignored.
	Leading and trailing whitespace is stripped from the keys and values.
	"""
	d = dict()
	for line in to_lines(file_path, True, True, "#"):
		parts = line.split("=", 1)
		if len(parts) != 2:
			continue
		key = parts[0].rstrip()
		if key in d:
			continue
		d[key] = parts[1].lstrip()
	return d

# string, (string | [string]), boolean -> None
def to_file(file_path, string_or_lines, overwrite=False):
	if overwrite:
		import os, os.path as osp
		if osp.isfile(file_path):
			os.remove(file_path)
	with open(file_path, "w", encoding="utf-8") as f:
		if isinstance(string_or_lines, str):
			f.write(string_or_lines)
		else:
			f.write("\n".join(string_or_lines))

# string, string -> None
def copy_dir_contents(src_dir, dst_dir):
	import os, os.path as osp, shutil
	os.makedirs(dst_dir, exist_ok=True)
	for name in sorted(os.listdir(src_dir)):
		src_path = osp.join(src_dir, name)
		dst_path = osp.join(dst_dir, name)
		if osp.isfile(src_path):
			shutil.copyfile(src_path, dst_path)
		else:
			shutil.copytree(src_path, dst_path)

# string, string, boolean -> None
def zip_dir(src, dst, include_top=False):
	"""Puts the contents of the directory 'src' in the zip file 'dst'.
	
	The zip directory structure will be relative to the source directory.
	Depending on whether 'include_top' is True, the source directory will be the
	top entry in the zip archive.
	"""
	import os, os.path as osp, zipfile
	zf = zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED)
	src = osp.abspath(src)
	if include_top:
		prefix = osp.dirname(src)
	else:
		prefix = src
	for root, dirs, files in os.walk(src, True):
		for filename in sorted(files):
			file_path = osp.join(root, filename)
			entry_path = osp.relpath(file_path, prefix)
			zf.write(file_path, entry_path)
	zf.close()

# datetime.timedelta -> string
def to_human_readable_duration(td):
	secs = td.total_seconds()
	hrs = secs // 3600
	secs -= hrs * 3600
	mins = secs // 60
	secs -= mins * 60
	ret = ""
	if hrs != 0:
		ret += "%d h" % hrs
	if mins != 0:
		ret += ("" if hrs == 0 else " ") + "%d min" % mins
	if secs != 0:
		ret += ("" if hrs == 0 and mins == 0 else " ") + "%d s" % secs
	return "0 s" if ret == "" else ret

# string -> None
def fail(msg):
	print("> Error: " + msg)
	print("Build failed.")
	exit(1)

# string -> boolean
def contains_files(root_dir):
	"""Recursively determines whether the given directory contains files.
	Subdirectories are not considered files."""
	import os
	for root, dirs, files in os.walk(root_dir):
		if len(files) > 0:
			return True
	return False

# string, [string], (string -> boolean) -> [string]
def collect_files_by_extension(root_dir, extensions=[], accept_fn=lambda x: True):
	import os, os.path as osp
	col = []
	for root, dirs, files in os.walk(root_dir):
		for filename in files:
			# string -> boolean
			def matches(ext):
				return filename.lower().endswith("." + ext.lower())
			path = osp.join(root, filename)
			if any((matches(ext) for ext in extensions)) and accept_fn(path):
				col.append(path)
	return col

# Example arguments: "/path/to/file.txt", {"key": "value"}, ["key_to_ignore"]
# In the example, "${key}" will be replaced with "value".
# string, {string: string}, [string] -> None
def substitute_in_file(filepath, subst_table={}, subst_ignore=[]):
	import os.path as osp, re
	# Read file
	text = None
	with open(filepath, "r") as f:
		text = f.read()
	
	# Perform text substitutions
	# Check for keys missing in file
	filename = osp.basename(filepath)
	for key, value in subst_table.items():
		if subst_ignore and key in subst_ignore:
			continue
		key = "${%s}" % key
		if not key in text:
			fail("Key '%s' not found in file '%s'."\
				% (key, filename))
		text = text.replace(key, value)
	
	# Check for unsubstituted keys in file
	m = re.match(r".*?\${([^}]*)}.*", text, re.DOTALL)
	if m:
		key = m.group(1)
		if not key in subst_ignore:
			fail("Unused key '${%s}' in file '%s'." \
				% (m.group(1), filename))
	
	# Write to file
	with open(filepath, "w") as f:
		f.write(text)

# string, string, string -> None
def copyfile_convert_line_endings(src_path, dst_path, ls):
	# src_path and dst_path may be identical
	with open(src_path, "r", newline=None) as src_file:
		lines = src_file.readlines()
	with open(dst_path, "w", newline=ls) as dst_file:
		dst_file.writelines(lines)


#===============================================================================
# Build-related utility functions
#===============================================================================

# string -> string
def slashes_to_dots(path):
	"""Converts a file path, e.g., '/path/to/file.txt', to a Java package path,
	e.g., 'path.to.file'. This function replaces backslashes and forward slashes
	with dots, and strips leading and trailing slashes."""
	import re
	return re.sub(r"\\|/", ".", path).strip(".")

# string -> string
def get_jre_dir(jre_file):
	import os.path as osp
	jre_comment = """
# Path to the Java runtime to be bundled with the builds. It must point to a
# directory containing 'bin' and 'lib' subdirectories. The readme.txt file
# contains additional info about the bundled Java runtime.
jre_linux=
	""".strip()
	if not osp.isfile(jre_file):
		to_file(jre_file, jre_comment)
		fail("No '%s' file was found, generated a new one. " % jre_file +\
			"Please fill out the path in the file and try again.")
	path = to_props(jre_file).get("jre_linux", "")
	if path == "":
		fail("Missing 'jre_linux' definition in %s." % jre_file)
	path = osp.expanduser(path)
	if not osp.isdir(path):
		fail("Invalid definition in '%s': '%s' is not a directory." % (jre_file, path))
	return path

# string, [string] -> boolean
def clean_dir(build_dir, skip_dirnames=[]):
	"""Clears the contents of the given directory, creating it if it doesn't
	exist yet. If the 'skip_dirnames' argument is non-empty, any direct (!)
	subdirectories that contain files and whose names are in the 'skip_dirnames'
	list will be preserved along with their contents.
	
	This function returns whether any files were actually preserved as a result
	of the 'skip_dirnames' argument."""
	
	import os, os.path as osp, shutil
	os.makedirs(build_dir, exist_ok=True)
	
	skipped_files = False
	for filename in os.listdir(build_dir):
		path = osp.join(build_dir, filename)
		if osp.isfile(path):
			os.remove(path)
		elif osp.isdir(path):
			if filename in skip_dirnames and contains_files(path):
				skipped_files = True
			else:
				shutil.rmtree(path)
	return skipped_files

# string -> [string]
def collect_jar_files(root_dir):
	"""Collects and returns jar files and native libs under the given directory.
	Sources are not included."""
	import os.path as osp
	# string -> boolean
	def accept_fn(path):
		name_l = osp.basename(path).lower()
		for suffix in ["-sources.jar", "-src.jar"]:
			if name_l.endswith(suffix):
				return False
		return True
	return collect_files_by_extension(root_dir, ["jar"], accept_fn)

def check_jar_eclipse_signatures(
	jar_path: str,
	signature_filenames: list[str]
) -> bool:
	import zipfile
	try:
		with zipfile.ZipFile(jar_path, 'r') as jar:
			jar_contents = jar.namelist()
			for signature_filename in signature_filenames:
				if signature_filename in jar_contents:
					return False
		return True
	except zipfile.BadZipFile:
		# Skip files that aren't valid zip/jar files
		return True

# Example strings for skip_classes argument:
# - com.docfetcherpro.gui
# - com.docfetcherpro.MainDesktop
def compile(
		build_dir: str,
		package_sub_path: str,
		main_class: str,
		jar_files: [str],
		skip_classes: [str],
		java_version: str = "17"):
	import os, os.path as osp, shutil
	from datetime import datetime
	from os.path import join
	
	src_dir = join(build_dir, "sources")
	dst_dir = join(build_dir, "classes")
	shutil.copytree("src", src_dir)
	os.makedirs(dst_dir, exist_ok=True)
	
	# Remove copied source files that are marked as to be skipped
	for root, dirs, files in os.walk(src_dir):
		for dirname in dirs:
			path = join(root, dirname)
			if slashes_to_dots(osp.relpath(path, src_dir)) in skip_classes:
				shutil.rmtree(path)
		for filename in files:
			name_no_ext, ext = osp.splitext(filename)
			if ext != ".java":
				continue
			path_no_ext = join(root, name_no_ext)
			pkg_path = slashes_to_dots(osp.relpath(path_no_ext, src_dir))
			if pkg_path in skip_classes:
				os.remove(join(root, filename))
	
	# Copy Tika mime types file to classes dir so it ends up in the jar file.
	# Without the mime types file, parsing of RTF files may fail.
	mimetypes_subpath = "org/apache/tika/mime/tika-mimetypes.xml"
	src_mimetypes_file = join(src_dir, mimetypes_subpath)
	dst_mimetypes_file = join(dst_dir, mimetypes_subpath)
	os.makedirs(osp.dirname(dst_mimetypes_file), exist_ok=True)
	shutil.copyfile(src_mimetypes_file, dst_mimetypes_file)
	
	print("Compiling source files with javac...")
	compile_paths = collect_files_by_extension(src_dir, ["java"])
	start = datetime.now()
	# Write the compiler arguments to a file instead of passing them directly,
	# to avoid running into an argument length limit.
	args = [
		# Don't depend on the locale, some source files contain non-ASCII
		# characters, e.g., some files from Tika.
		"-encoding", "UTF8",
		"-sourcepath", src_dir,
		"-d", dst_dir,
		"-classpath", ":".join(jar_files),
		# Pin both source and bytecode level so the build JDK's version does not
		# leak into the class files (a newer build JDK would otherwise emit class
		# files the target runtime cannot load).
		"-source", java_version,
		"-target", java_version,
		"-nowarn",
	] + compile_paths
	to_file(join(build_dir, "args-javac.txt"), "\n".join(args))
	# Using call_silent here because javac prints "notes" when there are
	# compilation warnings, despite the "-nowarn" argument. The compilation
	# warnings come from the imported Tika source code, so all we can do is
	# ignore them.
	call("javac", "@" + join(build_dir, "args-javac.txt"))
	duration = datetime.now() - start
	print("Compilation with javac took %d s." % duration.seconds)

# string -> string
def deploy_licenses(build_dir):
	import os, os.path as osp, shutil
	from os.path import join
	
	licenses_dir = join(build_dir, "licenses")
	licenses_file = licenses_dir + ".zip"
	os.makedirs(licenses_dir, exist_ok=True)
	
	# string -> boolean
	def is_license(filename):
		fname = filename.lower()
		for match_name in ["license", "licence", "lgpl", "about.html", "copying"]:
			if match_name in fname:
				return True
		return False
	
	# Create directories and copy license files
	for root, dirs, files in os.walk("lib"):
		for dirname in dirs:
			rel_path = osp.relpath(join(root, dirname), "lib")
			os.makedirs(join(licenses_dir, rel_path), exist_ok=True)
		for filename in files:
			if is_license(filename):
				src_path = join(root, filename)
				rel_path = osp.relpath(src_path, "lib")
				dst_path = join(licenses_dir, rel_path)
				shutil.copyfile(src_path, dst_path)
	
	# Remove empty directories
	for root, dirs, files in os.walk(licenses_dir, False):
		for dirname in dirs:
			dirpath = join(root, dirname)
			if len(os.listdir(dirpath)) == 0:
				os.rmdir(dirpath)
	
	# Special case: Copy lib/swt/about_files directory
	about_files_dir_dst = join(licenses_dir, "swt/about_files")
	if osp.isdir(about_files_dir_dst):
		shutil.rmtree(about_files_dir_dst)
	shutil.copytree(
		"lib/swt/about_files",
		about_files_dir_dst
	)
	
	# Create zip archive
	zip_dir(licenses_dir, licenses_file, False)
	shutil.rmtree(licenses_dir)
	return licenses_file

#===============================================================================
# Minor build-related utility functions
#===============================================================================

def add_jre(jre_dir: str, target_jre_path: str) -> None:
	import os, os.path as osp, shutil
	from os.path import join
	
	if osp.isdir(target_jre_path):
		shutil.rmtree(target_jre_path)
	copy_dir_contents(jre_dir, target_jre_path)
	
	# Set executable flags
	bin_dir = join(target_jre_path, "bin")
	for name in os.listdir(bin_dir):
		call("chmod", "+x", join(bin_dir, name))

def make_executable(file_path: str) -> None:
	call("chmod", "+x", file_path)

def copy_shell_script(
	src_file: str,
	dst_file: str,
	subst: dict[str, str] = {},
	subst_ignore: list[str] = []
) -> None:
	import os, os.path as osp, shutil
	os.makedirs(osp.dirname(dst_file), exist_ok=True)
	shutil.copyfile(src_file, dst_file)
	substitute_in_file(dst_file, subst, subst_ignore)
	make_executable(dst_file)

def copy_img_files(src_dir: str, dst_dir: str) -> None:
	import os.path as osp, shutil
	# string, [string] -> [string]
	def ignore_img_files(src, names):
		ignored_names = []
		accepted_exts = {
			"bmp", "gif", "ico", "jpeg", "jpg", "png", "tif", "tiff"
		}
		for name in names:
			ext = osp.splitext(name)[1].lower().lstrip(".")
			if not ext in accepted_exts:
				ignored_names.append(name)
		return ignored_names
	shutil.copytree(src_dir, dst_dir, ignore=ignore_img_files)
