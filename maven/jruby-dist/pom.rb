# frozen_string_literal: true

require 'rubygems/package'
require 'fileutils'
project 'JRuby Dist' do
  version = ENV['JRUBY_VERSION'] ||
            File.read(File.join(basedir, '..', '..', 'VERSION')).strip

  model_version '4.0.0'
  id "org.jruby:jruby-dist:#{version}"
  inherit "org.jruby:jruby-artifacts:#{version}"
  packaging 'pom'

  # Same as core/pom.rb
  properties("maven.build.timestamp.format": 'yyyy-MM-dd',
             "jruby.basedir": '${basedir}/../..')

  phase 'prepare-package' do
    plugin :dependency do
      execute_goals('unpack',
                    id: 'unpack jruby-stdlib',
                    stripVersion: 'true',
                    artifactItems: [{ groupId: 'org.jruby',
                                      artifactId: 'jruby-stdlib',
                                      version: '${project.version}',
                                      type: 'jar',
                                      overWrite: 'false',
                                      outputDirectory: '${project.build.directory}' }])
    end

    plugin :antrun do
      execute_goals('run',
                    id: 'unpack-ri-docs',
                    configuration: [xml('<target>

          <!-- Create download directory -->
          <mkdir dir="${project.build.directory}/rdoc/downloads"/>

          <!-- Download the .deb file -->
          <ftp action="get" server="rsync.osuosl.org" passive="yes" userid="anonymous" password=""
               remotedir="/debian/pool/main/r/ruby3.4" depends="yes">
            <fileset dir="${project.build.directory}/rdoc/downloads">
              <include name="ruby3.4-doc_3.4.5*.deb"/>
            </fileset>
          </ftp>

          <!-- Move the .deb file to a simple name (should be only one or this will fail) -->
          <move tofile="${project.build.directory}/rdoc/downloads/rubydoc.deb">
            <fileset dir="${project.build.directory}/rdoc/downloads" includes="ruby3.4-doc_3.4.5*.deb"/>
          </move>

          <!-- Extract .deb using ar -->
          <exec executable="ar" dir="${project.build.directory}/rdoc/downloads">
            <arg value="x"/>
            <arg value="rubydoc.deb"/>
          </exec>

          <!-- Create output directory -->
          <mkdir dir="${project.build.directory}/rdoc/unpacked"/>

          <!-- Unpack data.tar.xz -->
          <exec executable="tar" dir="${project.build.directory}/rdoc/downloads">
            <arg value="-xf"/>
            <arg value="data.tar.xz"/>
            <arg value="-C"/>
            <arg value="${project.build.directory}/rdoc/unpacked"/>
          </exec>
        </target>')])

      execute_goals('run',
                    id: 'generate-man-page',
                    configuration: [xml('<target>
          <mkdir dir="${jruby.basedir}/core/target/generated-man"/>
          <mkdir dir="${project.build.directory}/ronn-gems"/>
          <exec dir="${jruby.basedir}" executable="java" failonerror="true">
            <arg value="-Djruby.home=${jruby.basedir}"/>
            <arg value="-cp"/>
            <arg value="${jruby.basedir}/lib/jruby.jar"/>
            <arg value="org.jruby.main.Main"/>
            <arg value="-S"/>
            <arg value="gem"/>
            <arg value="install"/>
            <arg value="--no-document"/>
            <arg value="--install-dir"/>
            <arg value="${project.build.directory}/ronn-gems"/>
            <arg value="--version"/>
            <arg value="0.10.1"/>
            <arg value="ronn-ng"/>
          </exec>
          <exec dir="${jruby.basedir}" executable="java" failonerror="true">
            <env key="GEM_HOME" value="${project.build.directory}/ronn-gems"/>
            <arg value="-Djruby.home=${jruby.basedir}"/>
            <arg value="-cp"/>
            <arg value="${jruby.basedir}/lib/jruby.jar"/>
            <arg value="org.jruby.main.Main"/>
            <arg value="tool/man/man_page.rb"/>
            <arg value="core/target/generated-man/jruby.1"/>
            <arg value="--date"/>
            <arg value="${maven.build.timestamp}"/>
          </exec>
        </target>')])
    end

    execute :fix_executable_bits do |ctx|
      Dir[ File.join(ctx.project.build.directory.to_pathname,
                     'META-INF/jruby.home/bin/*') ].each do |f|
        next if f.match(/.(bat|exe|dll)$/)

        puts f
        begin
          File.chmod(0o755, f)
        rescue StandardError
          nil
        end
      end
    end
  end

  phase :package do
    plugin(:assembly, '2.4',
           recompressZippedFiles: true,
           tarLongFileMode: 'gnu') do
      execute_goals(:single, id: 'bin.tar.gz and bin.zip',
                             descriptors: ['src/main/assembly/bin.xml'])
    end
  end

  plugin(:invoker)

  plugin('net.ju-n.maven.plugins:checksum-maven-plugin')

  profile 'sonatype-oss-release' do
    plugin 'org.codehaus.mojo:build-helper-maven-plugin' do
      execute_goals('attach-artifact',
                    id: 'attach-checksums',
                    phase: :package,
                    artifacts: [{ file: '${project.build.directory}/jruby-dist-${project.version}-bin.tar.gz.sha256',
                                  classifier: :bin,
                                  type: 'tar.gz.sha256' },
                                { file: '${project.build.directory}/jruby-dist-${project.version}-bin.tar.gz.sha512',
                                  classifier: :bin,
                                  type: 'tar.gz.sha512' },
                                { file: '${project.build.directory}/jruby-dist-${project.version}-bin.zip.sha256',
                                  classifier: :bin,
                                  type: 'zip.sha256' },
                                { file: '${project.build.directory}/jruby-dist-${project.version}-bin.zip.sha512',
                                  classifier: :bin,
                                  type: 'zip.sha512' },
                                { file: '${project.build.directory}/jruby-dist-${project.version}-src.zip.sha256',
                                  classifier: :src,
                                  type: 'zip.sha256' },
                                { file: '${project.build.directory}/jruby-dist-${project.version}-src.zip.sha512',
                                  classifier: :src,
                                  type: 'zip.sha512' }])
    end
  end

  # since the source packages are done from the git repository we need
  # to be inside a git controlled directory. for example the source packages
  # itself does not contain the git repository and can not pack
  # the source packages itself !!

  profile 'source dist' do
    activation do
      file(exists: '../../.git')
    end

    phase 'prepare-package' do
      execute :pack_sources do |ctx|
        require 'fileutils'

        revision = `git log -1 --format="%H"`.chomp

        basefile = "#{ctx.project.build.directory}/#{ctx.project.artifactId}-#{ctx.project.version}-src"

        FileUtils.cd(File.join(ctx.project.basedir.to_s, '..', '..')) do
          ['tar.gz', 'zip'].each do |format|
            puts "create #{basefile}.#{format}"
            system("git archive --prefix 'jruby-#{ctx.project.version}/' --format #{format} #{revision} . -o #{basefile}.#{format}") || raise("error creating #{format}-file")
          end
        end
      end
      plugin 'org.codehaus.mojo:build-helper-maven-plugin' do
        execute_goal('attach-artifact',
                     id: 'attach-artifacts',
                     artifacts: [{ file: '${project.build.directory}/${project.build.finalName}-src.zip',
                                   type: 'zip',
                                   classifier: 'src' }])
      end
    end
  end
end
