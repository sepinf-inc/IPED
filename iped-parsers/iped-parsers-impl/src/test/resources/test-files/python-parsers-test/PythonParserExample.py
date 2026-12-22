'''
Python parser example.
To use python parsers, first you must install JEP, see https://github.com/sepinf-inc/IPED/wiki/User-Manual#python-modules
Save your parser in 'parsers' folder. The class name must be equal to the script name without the extension. 
For more info about general parser api, see https://github.com/sepinf-inc/IPED/wiki/Contributing
'''

from org.apache.tika.parser.csv import TextAndCSVParser


class PythonParserExample:
    '''
    Example of a python parser. This class must be thread safe.
    One way of achieving this is creating an immutable class i.e. do not create instance attributes.
    '''
    
    def getSupportedTypes(self, context):
        '''
        Returns:
            list of supported media types handled by this parser
        '''
        return ["text/plain"]

    
    def parse(self, stream, handler, metadata, context):
        '''
         Parses each item found in case of the supported types.
         
         Parameters:
            stream: org.apache.tika.io.TikaInputStream
                the raw (binary) content of the file
            handler: org.xml.sax.ContentHandler
                the content handler where you should output parsed content
            metadata: org.apache.tika.metadata.Metadata
                the metadata object from where you can get basic properties and store new parsed ones.
            context: org.apache.tika.parser.ParseContext
                the parsing context from where you can get parsing configuration
                
        Raises
            IOException: java.io.IOException
                if the file stream being read throws an IOException
            SAXException: org.xml.sax.SAXException
                if there is an error when writing the parser output to the handler.
            TikaException: org.apache.tika.exception.TikaException
                you can throw a TikaException if the file being parsed is corrupted or not supported.
        '''

        txtParser = TextAndCSVParser()

        '''
        The stream is an org.apache.tika.io.TikaInputStream: read the file contents
        from it using the java.io.InputStream API. Do not hold too much data in memory.
        If you need a file, the stream spools its contents to a temp file, deleted
        after parsing (no copy is done if the item already is a file):

        tmpFilePath = stream.getFile().getAbsolutePath()
        '''
        txtParser.parse(stream, handler, metadata, context)

        # populate parsed metadata to be shown as new item properties 
        metadata.add("propertyNameExample", "propertyValueExample")
