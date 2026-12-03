Summary: APPLICATION_SUMMARY
Name: APPLICATION_PACKAGE
Version: APPLICATION_VERSION
Release: APPLICATION_RELEASE
License: APPLICATION_LICENSE_TYPE
Vendor: APPLICATION_VENDOR

%if "xAPPLICATION_URL" != "x"
URL: APPLICATION_URL
%endif

%if "xAPPLICATION_PREFIX" != "x"
Prefix: APPLICATION_PREFIX
%endif

Provides: APPLICATION_PACKAGE

%if "xAPPLICATION_GROUP" != "x"
Group: APPLICATION_GROUP
%endif

Autoprov: 0
Autoreq: 0

Requires: /bin/sh, systemd, coreutils, glibc, grep
# %pre runs find to keep the configuration example on upgrade
Requires(pre): findutils

#comment line below to enable effective jar compression
#it could easily get your package size from 40 to 15Mb but
#build time will substantially increase and it may require unpack200/system java to install
%define __jar_repack %{nil}

# on RHEL we got unwanted improved debugging enhancements
%define _build_id_links none

%define package_filelist %{_builddir}/%{name}.files
%define app_filelist %{_builddir}/%{name}.app.files
%define filesystem_filelist %{_builddir}/%{name}.filesystem.files

%define default_filesystem / /opt /usr /usr/bin /usr/lib /usr/local /usr/local/bin /usr/local/lib

%description
APPLICATION_DESCRIPTION

%global __os_install_post %{nil}

%prep

%build

%install
rm -rf %{buildroot}
install -d -m 755 %{buildroot}APPLICATION_DIRECTORY
cp -r %{_sourcedir}APPLICATION_DIRECTORY/* %{buildroot}APPLICATION_DIRECTORY
if [ "$(echo %{_sourcedir}/lib/systemd/system/*.service)" != '%{_sourcedir}/lib/systemd/system/*.service' ]; then
  install -d -m 755 %{buildroot}/lib/systemd/system
  cp %{_sourcedir}/lib/systemd/system/*.service %{buildroot}/lib/systemd/system
fi
%if "xAPPLICATION_LICENSE_FILE" != "x"
  %define license_install_file %{_defaultlicensedir}/%{name}-%{version}/%{basename:APPLICATION_LICENSE_FILE}
  install -d -m 755 "%{buildroot}%{dirname:%{license_install_file}}"
  install -m 644 "APPLICATION_LICENSE_FILE" "%{buildroot}%{license_install_file}"
%endif
(cd %{buildroot} && find . -path ./lib/systemd -prune -o -type d -print) | sed -e 's/^\.//' -e '/^$/d' | sort > %{app_filelist}
{ rpm -ql filesystem || echo %{default_filesystem}; } | sort > %{filesystem_filelist}
comm -23 %{app_filelist} %{filesystem_filelist} > %{package_filelist}
sed -i -e 's/.*/%dir "&"/' %{package_filelist}
(cd %{buildroot} && find . -not -type d) | sed -e 's/^\.//' -e 's/.*/"&"/' >> %{package_filelist}
%if "xAPPLICATION_LICENSE_FILE" != "x"
  sed -i -e 's|"%{license_install_file}"||' -e '/^$/d' %{package_filelist}
%endif

%files -f %{package_filelist}
%if "xAPPLICATION_LICENSE_FILE" != "x"
  %license "%{license_install_file}"
%endif

%post
package_type=rpm
LAUNCHER_AS_SERVICE_SCRIPTS
DESKTOP_COMMANDS_INSTALL
LAUNCHER_AS_SERVICE_COMMANDS_INSTALL

%pre
package_type=rpm
COMMON_SCRIPTS
LAUNCHER_AS_SERVICE_SCRIPTS
if [ "$1" -gt 1 ]; then
  :; LAUNCHER_AS_SERVICE_COMMANDS_UNINSTALL
  # Both editions ship as the "metricshub" package: when this upgrade replaces the other edition,
  # stop its service now so the two agents never run side by side (its own %preun disables it).
  # Never fail here: systemd refuses to disable the linked unit that JDK 21 builds created
  systemctl stop 'metricshub-*-service.service' || :
  # Older packages shipped the example as lib/config/metricshub-example.yaml, which the agent loaded as
  # configuration, merged with the other files. This package ships it under lib/config/example and rpm removes
  # the old file: keep the file in use (edited or not) so that the agent monitors the same resources. When it is
  # the only configuration file, it becomes metricshub.yaml; otherwise it becomes metricshub-example-preserved.yaml,
  # which the agent merges before the other files so that they keep precedence (delete it to stop merging it)
  config_dir=APPLICATION_DIRECTORY/lib/config
  if [ -f "$config_dir/metricshub-example.yaml" ]; then
    if [ -z "$(find -L "$config_dir" -maxdepth 1 -type f \( -iname '*.yaml' -o -iname '*.yml' -o -iname '*.vm' \) ! -name metricshub-example.yaml ! -name metricshub-ui.yaml)" ]; then
      cp -p "$config_dir/metricshub-example.yaml" "$config_dir/metricshub.yaml"
    else
      # Never overwrite a file: when the name is taken (by an interrupted upgrade, for instance), keep the example
      # under a dated name, merged in no particular order as it was before this upgrade
      preserved="$config_dir/metricshub-example-preserved.yaml"
      if [ -e "$preserved" ]; then
        preserved="$config_dir/metricshub-example-preserved-$(date +%%Y%%m%%d%%H%%M%%S).yaml"
      fi
      cp -p "$config_dir/metricshub-example.yaml" "$preserved"
    fi
  fi
fi

%preun
package_type=rpm
COMMON_SCRIPTS
DESKTOP_SCRIPTS
LAUNCHER_AS_SERVICE_SCRIPTS
DESKTOP_COMMANDS_UNINSTALL
LAUNCHER_AS_SERVICE_COMMANDS_UNINSTALL

if [ -d APPLICATION_DIRECTORY ]; then
  if [ -L APPLICATION_DIRECTORY/config ]; then
    rm -f APPLICATION_DIRECTORY/config
  fi

  if [ -L APPLICATION_DIRECTORY/connectors ]; then
    rm -f APPLICATION_DIRECTORY/connectors
  fi

  if [ -L APPLICATION_DIRECTORY/security ]; then
    rm -f APPLICATION_DIRECTORY/security
  fi

  if [ -L APPLICATION_DIRECTORY/otel ]; then
    rm -f APPLICATION_DIRECTORY/otel
  fi

  if [ -L APPLICATION_DIRECTORY/logs ]; then
    rm -f APPLICATION_DIRECTORY/logs
  fi

  if [ -L APPLICATION_DIRECTORY/LICENSE ]; then
    rm -f APPLICATION_DIRECTORY/LICENSE
  fi
  
  if [ -L APPLICATION_DIRECTORY/extensions ]; then
    rm -f APPLICATION_DIRECTORY/extensions
  fi

  if [ -L APPLICATION_DIRECTORY/alert-rules ]; then
    rm -f APPLICATION_DIRECTORY/alert-rules
  fi
fi

# Remove the upgrade staging directory on package removal ($1 == 0), not on upgrade ($1 == 1),
# where a pending upgrade transaction must survive
if [ "$1" = "0" ]; then
  rm -rf APPLICATION_DIRECTORY/lib/upgrade
fi

%clean

%posttrans
package_type=rpm
LAUNCHER_AS_SERVICE_SCRIPTS
# On upgrade the previous package's %preun runs after this package's %post, and older packages
# deleted the service's multi-user.target.wants link there: enable the service again
LAUNCHER_AS_SERVICE_COMMANDS_INSTALL

if [ -d APPLICATION_DIRECTORY ]; then
  if [ ! -e  APPLICATION_DIRECTORY/config ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/config config
  fi

  if [ ! -e  APPLICATION_DIRECTORY/connectors ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/connectors connectors
  fi
 
  if [ ! -e  APPLICATION_DIRECTORY/security ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/security security
  fi

  if [ ! -e  APPLICATION_DIRECTORY/otel ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/otel otel
  fi

  if [ ! -e  APPLICATION_DIRECTORY/logs ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/logs logs
  fi

  if [ ! -e  APPLICATION_DIRECTORY/LICENSE ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/LICENSE LICENSE
  fi
  
  if [ ! -e  APPLICATION_DIRECTORY/extensions ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/extensions extensions
  fi

  if [ ! -e  APPLICATION_DIRECTORY/alert-rules ]; then
    cd APPLICATION_DIRECTORY && ln -s lib/alert-rules alert-rules
  fi
fi
